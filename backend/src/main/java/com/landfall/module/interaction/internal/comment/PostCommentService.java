package com.landfall.module.interaction.internal.comment;

import com.landfall.common.activity.ActivityAction;
import com.landfall.common.activity.ActivityLogRecorder;
import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.common.api.PageQuery;
import com.landfall.common.api.PageResult;
import com.landfall.common.api.PaginationProperties;
import com.landfall.common.persistence.TransactionTemplates;
import com.landfall.module.auth.UserDirectory;
import com.landfall.module.auth.UserSummary;
import com.landfall.module.auth.UserWriteGuard;
import com.landfall.module.interaction.CommentModerationService;
import com.landfall.module.moderation.SensitiveCheckResult;
import com.landfall.module.moderation.SensitiveWordGuard;
import com.landfall.module.moderation.SensitiveWordLevel;
import com.landfall.module.post.PostInteractionSupport;
import java.sql.Array;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 两级平铺评论：一级评论分页带回复预览，或按 {@code rootId} 展开回复；发表/删除同事务维护公开评论数。
 *
 * <p>前台可见性与 {@link CommentAccessPolicy} 同口径（{@code NORMAL} 全员可见，本人 {@code SHADOW_HIDDEN}
 * 阿瓦隆软隐藏与 {@code TAKEDOWN} 仅作者可见，{@code DELETED} 对前台不可见）；一级评论分页固定最多
 * 4 条数据 SQL（计数、根切片、回复预览窗口、作者批量回填），不随评论行数线性膨胀。
 *
 * <p>公开评论数唯一计算不变量见 {@code CommentModerationService#EXACT_PUBLIC_COUNT_SQL}：
 * 根 {@code NORMAL} 且（无根或其根仍 {@code NORMAL}）才计入，避免下架根评论后子回复残留幽灵计数。
 */
@Service
class PostCommentService {

    private static final int PREVIEW_REPLIES = 2;
    private static final String STATUS_NORMAL = "NORMAL";
    private static final String STATUS_DELETED = "DELETED";
    private static final String DELETED_USER_NICKNAME = "已注销用户";

    /** 前台可见谓词：与 {@link CommentAccessPolicy#canView} 同口径，测试对拍防漂移。 */
    private static final String VIEWER_VISIBLE_PREDICATE =
            """
            (c.status = 'NORMAL'
             OR (?::uuid IS NOT NULL AND c.user_id = ?::uuid AND c.status IN ('SHADOW_HIDDEN', 'TAKEDOWN')))
            """;

    private static final String SELECT_COMMENT_COLUMNS =
            "SELECT c.id, c.post_id, c.user_id, c.root_id, c.parent_id, c.reply_to_user_id, c.content, c.status, c.created_at, c.like_count";

    private static final String COUNT_VISIBLE_ROOTS_SQL =
            "SELECT COUNT(*) FROM comments c WHERE c.post_id = ?::uuid AND c.root_id IS NULL AND "
                    + VIEWER_VISIBLE_PREDICATE;

    private static final String SELECT_VISIBLE_ROOTS_PREFIX = SELECT_COMMENT_COLUMNS
            + " FROM comments c WHERE c.post_id = ?::uuid AND c.root_id IS NULL AND "
            + VIEWER_VISIBLE_PREDICATE;

    private static final String ROOTS_ORDER_LATEST = " ORDER BY c.created_at DESC, c.id DESC LIMIT ? OFFSET ?";
    private static final String ROOTS_ORDER_HOT =
            " ORDER BY c.like_count DESC, c.created_at DESC, c.id DESC LIMIT ? OFFSET ?";

    /**
     * 单条窗口函数 SQL 同时取每楼可见回复总数与前 2 条预览明细，合并原「回复计数 + 逐楼预览」两条查询。
     */
    private static final String REPLY_PREVIEW_WINDOW_SQL =
            ("""
            WITH filtered AS (
                SELECT c.id, c.post_id, c.user_id, c.root_id, c.parent_id, c.reply_to_user_id,
                       c.content, c.status, c.created_at, c.like_count,
                       COUNT(*) OVER (PARTITION BY c.root_id) AS total_replies,
                       ROW_NUMBER() OVER (PARTITION BY c.root_id ORDER BY c.created_at ASC, c.id ASC) AS rn
                FROM comments c
                WHERE c.post_id = ?::uuid
                  AND c.root_id = ANY(?::uuid[])
                  AND %s
            )
            SELECT id, post_id, user_id, root_id, parent_id, reply_to_user_id, content, status, created_at, like_count, total_replies
            FROM filtered
            WHERE rn <= ?
            ORDER BY created_at ASC, id ASC
            """)
                    .formatted(VIEWER_VISIBLE_PREDICATE);

    private static final String COUNT_VISIBLE_REPLIES_SQL =
            "SELECT COUNT(*) FROM comments c WHERE c.post_id = ?::uuid AND c.root_id = ?::uuid AND "
                    + VIEWER_VISIBLE_PREDICATE;

    private static final String SELECT_VISIBLE_REPLIES_SQL = SELECT_COMMENT_COLUMNS
            + " FROM comments c WHERE c.post_id = ?::uuid AND c.root_id = ?::uuid AND "
            + VIEWER_VISIBLE_PREDICATE
            + " ORDER BY c.created_at ASC, c.id ASC LIMIT ? OFFSET ?";

    private final CommentMapper commentMapper;
    private final UserWriteGuard userWriteGuard;
    private final PostInteractionSupport postInteractionSupport;
    private final ActivityLogRecorder activityLogRecorder;
    private final UserDirectory userDirectory;
    private final CommentAccessPolicy commentAccessPolicy;
    private final PaginationProperties paginationProperties;
    private final TransactionTemplate transactionTemplate;
    private final TransactionTemplate readOnlyRepeatableReadTemplate;
    private final SensitiveWordGuard sensitiveWordGuard;
    private final JdbcTemplate jdbcTemplate;

    PostCommentService(
            CommentMapper commentMapper,
            UserWriteGuard userWriteGuard,
            PostInteractionSupport postInteractionSupport,
            ActivityLogRecorder activityLogRecorder,
            UserDirectory userDirectory,
            CommentAccessPolicy commentAccessPolicy,
            PaginationProperties paginationProperties,
            TransactionTemplate transactionTemplate,
            SensitiveWordGuard sensitiveWordGuard,
            JdbcTemplate jdbcTemplate) {
        this.commentMapper = commentMapper;
        this.userWriteGuard = userWriteGuard;
        this.postInteractionSupport = postInteractionSupport;
        this.activityLogRecorder = activityLogRecorder;
        this.userDirectory = userDirectory;
        this.commentAccessPolicy = commentAccessPolicy;
        this.paginationProperties = paginationProperties;
        this.transactionTemplate = transactionTemplate;
        this.readOnlyRepeatableReadTemplate = TransactionTemplates.readOnlyRepeatableRead(transactionTemplate);
        this.sensitiveWordGuard = sensitiveWordGuard;
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * 发表评论或回复：高危敏感词当场拦截（{@code 30004}），一般级按阿瓦隆流程落 {@code SHADOW_HIDDEN}
     * 仅本人与后台可见；回复目标与所属根必须同为 {@code NORMAL}，禁止在隐藏/下架/已删楼层追加回复。
     */
    CommentItemResp create(UUID userId, UUID postId, CreateCommentReq req) {
        String content = req.content().trim();
        // DFA 检查在加行锁前执行，避免慢检查占着 posts 行锁。
        SensitiveCheckResult sensitive = sensitiveWordGuard.check(content);
        if (sensitive.hit() && sensitive.highestLevel() == SensitiveWordLevel.HIGH) {
            throw new BusinessException(
                    ErrorCode.SENSITIVE_WORD_DETECTED, "评论包含敏感词：" + String.join("、", sensitive.matchedWords()));
        }
        String status = sensitive.hit() ? "SHADOW_HIDDEN" : STATUS_NORMAL;

        return transactionTemplate.execute(txStatus -> {
            userWriteGuard.lockActiveActor(userId);
            postInteractionSupport.lockInteractablePost(userId, postId);
            CommentEntity parent = null;
            if (req.parentId() != null) {
                parent = commentMapper.selectById(req.parentId());
                requireReplyParent(parent, postId);
                if (parent.getRootId() != null) {
                    requireReplyParent(commentMapper.selectById(parent.getRootId()), postId);
                }
            }
            CommentEntity entity = parent == null
                    ? CommentEntity.root(postId, userId, content, status)
                    : CommentEntity.reply(
                            postId,
                            userId,
                            parent.getRootId() != null ? parent.getRootId() : parent.getId(),
                            parent.getId(),
                            parent.getUserId(),
                            content,
                            status);
            commentMapper.insert(entity);
            postInteractionSupport.setCommentCount(postId, (int) exactPublicCount(postId));
            activityLogRecorder.record(userId, ActivityAction.COMMENT_CREATE, postId);
            // 回读拿数据库时间戳并在事务内批量组装评论者与被回复人昵称头像。
            CommentEntity inserted = commentMapper.selectById(entity.getId());
            Map<UUID, UserSummary> users = batchUsers(List.of(inserted), List.of());
            return toItem(inserted, users, null, List.of(), Set.of());
        });
    }

    /** 游客可读：一级评论分页（带前 2 条回复预览与每楼回复总数），或按 rootId 展开该一级评论的回复。 */
    PageResult<CommentItemResp> list(
            UUID viewerId, UUID postId, UUID rootId, String sort, Integer page, Integer pageSize) {
        return readOnlyRepeatableReadTemplate.execute(
                status -> listInSnapshot(viewerId, postId, rootId, sort, page, pageSize));
    }

    private PageResult<CommentItemResp> listInSnapshot(
            UUID viewerId, UUID postId, UUID rootId, String sort, Integer page, Integer pageSize) {
        // 私密/非互关/下架/已删作品统一 30001，评论列表不泄漏任何作品存在性。
        postInteractionSupport.requireViewableCounts(viewerId, postId);
        String normalizedSort = normalizeSort(sort);
        PageQuery query = paginationProperties.resolve(page, pageSize);
        if (rootId == null) {
            return listRoots(viewerId, postId, query, normalizedSort);
        }
        return listReplies(viewerId, postId, rootId, query);
    }

    private static String normalizeSort(String sort) {
        if (sort == null || sort.isBlank()) {
            return "LATEST";
        }
        String normalized = sort.strip().toUpperCase(java.util.Locale.ROOT);
        return switch (normalized) {
            case "LATEST", "HOT" -> normalized;
            default -> throw new BusinessException(ErrorCode.BAD_REQUEST, "sort 仅支持 LATEST / HOT");
        };
    }

    /** 前台仅评论作者本人自删：置 {@code DELETED} 终态并同事务重算公开评论数。 */
    void delete(UUID userId, UUID commentId) {
        CommentEntity comment = commentMapper.selectById(commentId);
        if (comment == null || comment.isDeleted()) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }
        if (!comment.getUserId().equals(userId)) {
            if (!isCommentVisibleToNonAuthor(userId, comment)) {
                throw new BusinessException(ErrorCode.NOT_FOUND);
            }
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        transactionTemplate.executeWithoutResult(status -> {
            userWriteGuard.lockActiveActor(userId);
            postInteractionSupport.lockPostsInOrder(List.of(comment.getPostId()));
            int rows = jdbcTemplate.update(
                    "UPDATE comments SET status = 'DELETED' WHERE id = ?::uuid AND status <> 'DELETED'",
                    commentId.toString());
            if (rows == 0) {
                // 并发已删：与不存在同响应。
                throw new BusinessException(ErrorCode.NOT_FOUND);
            }
            // 子回复状态保留不变：根评论转 DELETED 后自动退出公开计数与前台可见。
            postInteractionSupport.setCommentCount(comment.getPostId(), (int) exactPublicCount(comment.getPostId()));
        });
    }

    private boolean isCommentVisibleToNonAuthor(UUID viewerId, CommentEntity comment) {
        if (postInteractionSupport
                .findViewableCounts(viewerId, List.of(comment.getPostId()))
                .isEmpty()) {
            return false;
        }
        if (!commentAccessPolicy.canView(viewerId, comment.getUserId(), comment.getStatus())) {
            return false;
        }
        if (comment.getRootId() != null) {
            CommentEntity root = commentMapper.selectById(comment.getRootId());
            return root != null && commentAccessPolicy.canView(viewerId, root.getUserId(), root.getStatus());
        }
        return true;
    }

    private PageResult<CommentItemResp> listRoots(UUID viewerId, UUID postId, PageQuery query, String sort) {
        Long counted = jdbcTemplate.queryForObject(
                COUNT_VISIBLE_ROOTS_SQL, Long.class, postId.toString(), toViewer(viewerId), toViewer(viewerId));
        long total = counted == null ? 0L : counted;
        if (total == 0) {
            return PageResult.of(List.of(), query, 0);
        }
        String orderSql = "HOT".equals(sort) ? ROOTS_ORDER_HOT : ROOTS_ORDER_LATEST;
        List<CommentEntity> roots = jdbcTemplate.query(
                SELECT_VISIBLE_ROOTS_PREFIX + orderSql,
                (rs, rowNum) -> mapComment(rs),
                postId.toString(),
                toViewer(viewerId),
                toViewer(viewerId),
                query.pageSize(),
                query.offset());
        if (roots.isEmpty()) {
            return PageResult.of(List.of(), query, total);
        }
        List<UUID> rootIds = roots.stream().map(CommentEntity::getId).toList();
        List<ReplyPreviewRow> previews = queryReplyPreviews(postId, rootIds, viewerId);
        Map<UUID, Long> replyCounts = new LinkedHashMap<>();
        Map<UUID, List<CommentItemResp>> previewByRoot = new LinkedHashMap<>();
        for (ReplyPreviewRow preview : previews) {
            replyCounts.putIfAbsent(preview.rootId(), preview.totalReplies());
        }
        Map<UUID, UserSummary> users = batchUsers(roots, previews);
        Set<UUID> likedIds = likedCommentIds(viewerId, collectCommentIds(roots, previews));
        for (ReplyPreviewRow preview : previews) {
            previewByRoot
                    .computeIfAbsent(preview.rootId(), key -> new ArrayList<>())
                    .add(toItem(preview.toEntity(), users, null, List.of(), likedIds));
        }
        List<CommentItemResp> items = roots.stream()
                .map(root -> toItem(
                        root,
                        users,
                        replyCounts.getOrDefault(root.getId(), 0L),
                        previewByRoot.getOrDefault(root.getId(), List.of()),
                        likedIds))
                .toList();
        return PageResult.of(items, query, total);
    }

    /** 当前页涉及的全部评论 ID（根评论 + 预览回复），供一次 IN 查询批量判定「我是否已赞」。 */
    private static List<UUID> collectCommentIds(List<CommentEntity> roots, List<ReplyPreviewRow> previews) {
        List<UUID> ids = new ArrayList<>(roots.size() + previews.size());
        for (CommentEntity root : roots) {
            ids.add(root.getId());
        }
        for (ReplyPreviewRow preview : previews) {
            ids.add(preview.id());
        }
        return ids;
    }

    /** 当前访问者对这批评论的点赞集合：一条 IN 查询批量取，避免逐条查库；游客直接空集。 */
    private Set<UUID> likedCommentIds(UUID viewerId, Collection<UUID> commentIds) {
        if (viewerId == null || commentIds.isEmpty()) {
            return Set.of();
        }
        Set<UUID> liked = new java.util.LinkedHashSet<>();
        jdbcTemplate.query(
                con -> {
                    PreparedStatement ps = con.prepareStatement(
                            "SELECT comment_id FROM comment_likes WHERE user_id = ?::uuid AND comment_id = ANY(?::uuid[])");
                    ps.setString(1, viewerId.toString());
                    ps.setArray(2, con.createArrayOf("uuid", commentIds.toArray()));
                    return ps;
                },
                rs -> {
                    liked.add(rs.getObject("comment_id", UUID.class));
                });
        return liked;
    }

    private PageResult<CommentItemResp> listReplies(UUID viewerId, UUID postId, UUID rootId, PageQuery query) {
        CommentEntity root = commentMapper.selectById(rootId);
        if (root == null
                || !root.getPostId().equals(postId)
                || root.getRootId() != null
                || !commentAccessPolicy.canView(viewerId, root.getUserId(), root.getStatus())) {
            // 跨作品 rootId、二级评论当根展开与不可见根统一 40003，堵死 rootId IDOR。
            throw new BusinessException(ErrorCode.COMMENT_PARENT_NOT_FOUND);
        }
        Long counted = jdbcTemplate.queryForObject(
                COUNT_VISIBLE_REPLIES_SQL,
                Long.class,
                postId.toString(),
                rootId.toString(),
                toViewer(viewerId),
                toViewer(viewerId));
        long total = counted == null ? 0L : counted;
        if (total == 0) {
            return PageResult.of(List.of(), query, 0);
        }
        List<CommentEntity> replies = jdbcTemplate.query(
                SELECT_VISIBLE_REPLIES_SQL,
                (rs, rowNum) -> mapComment(rs),
                postId.toString(),
                rootId.toString(),
                toViewer(viewerId),
                toViewer(viewerId),
                query.pageSize(),
                query.offset());
        Map<UUID, UserSummary> users = batchUsers(replies, List.of());
        Set<UUID> likedIds = likedCommentIds(
                viewerId, replies.stream().map(CommentEntity::getId).toList());
        List<CommentItemResp> items = replies.stream()
                .map(reply -> toItem(reply, users, null, List.of(), likedIds))
                .toList();
        return PageResult.of(items, query, total);
    }

    private List<ReplyPreviewRow> queryReplyPreviews(UUID postId, List<UUID> rootIds, UUID viewerId) {
        return jdbcTemplate.query(
                con -> {
                    PreparedStatement ps = con.prepareStatement(REPLY_PREVIEW_WINDOW_SQL);
                    ps.setString(1, postId.toString());
                    Array rootArray = con.createArrayOf("uuid", rootIds.toArray());
                    ps.setArray(2, rootArray);
                    ps.setString(3, toViewer(viewerId));
                    ps.setString(4, toViewer(viewerId));
                    ps.setInt(5, PREVIEW_REPLIES);
                    return ps;
                },
                (rs, rowNum) -> new ReplyPreviewRow(
                        rs.getObject("id", UUID.class),
                        rs.getObject("post_id", UUID.class),
                        rs.getObject("user_id", UUID.class),
                        rs.getObject("root_id", UUID.class),
                        rs.getObject("parent_id", UUID.class),
                        rs.getObject("reply_to_user_id", UUID.class),
                        rs.getString("content"),
                        rs.getString("status"),
                        rs.getLong("like_count"),
                        rs.getObject("created_at", OffsetDateTime.class),
                        rs.getLong("total_replies")));
    }

    /** 收集根评论与预览回复涉及的全部用户 ID，一次批量回填昵称头像。 */
    private Map<UUID, UserSummary> batchUsers(List<CommentEntity> comments, List<ReplyPreviewRow> previews) {
        Set<UUID> userIds = new LinkedHashSet<>();
        for (CommentEntity comment : comments) {
            userIds.add(comment.getUserId());
            if (comment.getReplyToUserId() != null) {
                userIds.add(comment.getReplyToUserId());
            }
        }
        for (ReplyPreviewRow preview : previews) {
            userIds.add(preview.userId());
            if (preview.replyToUserId() != null) {
                userIds.add(preview.replyToUserId());
            }
        }
        if (userIds.isEmpty()) {
            return Map.of();
        }
        return userDirectory.findAllByIds(userIds);
    }

    private long exactPublicCount(UUID postId) {
        Long counted = jdbcTemplate.queryForObject(
                CommentModerationService.EXACT_PUBLIC_COUNT_SQL, Long.class, postId.toString());
        return counted == null ? 0L : counted;
    }

    /** 回复目标校验：父（或根）必须存在、属于同一作品且仍 {@code NORMAL}，否则统一 {@code 40003}。 */
    private void requireReplyParent(CommentEntity parent, UUID postId) {
        if (parent == null || !parent.getPostId().equals(postId) || !STATUS_NORMAL.equals(parent.getStatus())) {
            throw new BusinessException(ErrorCode.COMMENT_PARENT_NOT_FOUND);
        }
    }

    private CommentItemResp toItem(
            CommentEntity comment,
            Map<UUID, UserSummary> users,
            Long replyCount,
            List<CommentItemResp> replies,
            Set<UUID> likedIds) {
        UserSummary author = users.get(comment.getUserId());
        String nickname = author == null ? DELETED_USER_NICKNAME : author.nickname();
        String avatarUrl = author == null ? null : author.avatarUrl();
        String replyToNickname = null;
        if (comment.getReplyToUserId() != null) {
            UserSummary replyTo = users.get(comment.getReplyToUserId());
            replyToNickname = replyTo == null ? DELETED_USER_NICKNAME : replyTo.nickname();
        }
        return new CommentItemResp(
                comment.getId(),
                comment.getPostId(),
                comment.getUserId(),
                nickname,
                avatarUrl,
                comment.getContent(),
                comment.getCreatedAt(),
                comment.getRootId(),
                replyToNickname,
                replyCount,
                comment.getLikeCount(),
                likedIds.contains(comment.getId()),
                replies);
    }

    private static CommentEntity mapComment(ResultSet rs) throws SQLException {
        CommentEntity entity = new CommentEntity();
        entity.id = rs.getObject("id", UUID.class);
        entity.postId = rs.getObject("post_id", UUID.class);
        entity.userId = rs.getObject("user_id", UUID.class);
        entity.rootId = rs.getObject("root_id", UUID.class);
        entity.parentId = rs.getObject("parent_id", UUID.class);
        entity.replyToUserId = rs.getObject("reply_to_user_id", UUID.class);
        entity.content = rs.getString("content");
        entity.status = rs.getString("status");
        entity.likeCount = rs.getLong("like_count");
        OffsetDateTime createdAt = rs.getObject("created_at", OffsetDateTime.class);
        entity.createdAt = createdAt == null ? null : createdAt.toInstant();
        return entity;
    }

    private static String toViewer(UUID viewerId) {
        return viewerId == null ? null : viewerId.toString();
    }

    /** 预览回复投影行：窗口函数一次带回每楼回复总数与前 2 条明细。 */
    private record ReplyPreviewRow(
            UUID id,
            UUID postId,
            UUID userId,
            UUID rootId,
            UUID parentId,
            UUID replyToUserId,
            String content,
            String status,
            long likeCount,
            OffsetDateTime createdAt,
            long totalReplies) {

        CommentEntity toEntity() {
            CommentEntity entity = new CommentEntity();
            entity.id = id;
            entity.postId = postId;
            entity.userId = userId;
            entity.rootId = rootId;
            entity.parentId = parentId;
            entity.replyToUserId = replyToUserId;
            entity.content = content;
            entity.status = status;
            entity.likeCount = likeCount;
            entity.createdAt = createdAt == null ? null : createdAt.toInstant();
            return entity;
        }
    }
}
