package com.landfall.module.interaction;

import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.module.auth.UserDirectory;
import com.landfall.module.auth.UserSummary;
import com.landfall.module.post.PostInteractionSupport;
import java.sql.Array;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 互动模块向 {@code module.ai} 暴露的跨模块门面：公开评论总结采样、
 * 异步 AI 合规审核状态流转、待复审队列查询与人工复审裁决。
 *
 * <p>严格隔离 {@code SHADOW_HIDDEN} / {@code TAKEDOWN} / {@code DELETED} 评论（绝不泄入公开 AI 总结），
 * 后台队列与人工裁决同步隔离 {@code PRIVATE} 与已删作品下的评论并维护公开评论数不变量。
 */
@Service
public class CommentAiSupport {

    private static final String DELETED_USER_NICKNAME = "已注销用户";

    private static final String PUBLIC_SNIPPETS_SQL =
            """
            SELECT c.id, c.user_id, c.content
              FROM comments c
              LEFT JOIN comments r ON r.id = c.root_id
             WHERE c.post_id = ?::uuid
               AND c.status = 'NORMAL'
               AND (c.root_id IS NULL OR r.status = 'NORMAL')
             ORDER BY c.created_at DESC, c.id DESC
             LIMIT ?
            """;

    private static final String SELECT_CANDIDATE_SQL =
            """
            SELECT id, post_id, user_id, content, status, audit_status
              FROM comments
             WHERE id = ?::uuid
               AND status = 'NORMAL'
               AND audit_status = 'PENDING_AI'
            """;

    private final JdbcTemplate jdbcTemplate;
    private final PostInteractionSupport postInteractionSupport;
    private final UserDirectory userDirectory;

    public CommentAiSupport(
            JdbcTemplate jdbcTemplate, PostInteractionSupport postInteractionSupport, UserDirectory userDirectory) {
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate must not be null");
        this.postInteractionSupport =
                Objects.requireNonNull(postInteractionSupport, "postInteractionSupport must not be null");
        this.userDirectory = Objects.requireNonNull(userDirectory, "userDirectory must not be null");
    }

    /** 仅采样自身与所属根评论同为 {@code NORMAL} 的公开评论供详情页 AI 总结使用。 */
    @Transactional(readOnly = true)
    public List<PublicCommentSnippet> findPublicCommentsForSummary(UUID postId, int limit) {
        Objects.requireNonNull(postId, "postId must not be null");
        if (limit <= 0) {
            return List.of();
        }
        List<SnippetRow> rows = jdbcTemplate.query(
                PUBLIC_SNIPPETS_SQL,
                (rs, rowNum) -> new SnippetRow(
                        rs.getObject("id", UUID.class), rs.getObject("user_id", UUID.class), rs.getString("content")),
                postId.toString(),
                limit);
        if (rows.isEmpty()) {
            return List.of();
        }
        Map<UUID, UserSummary> users = userDirectory.findAllByIds(
                rows.stream().map(SnippetRow::userId).distinct().toList());
        return rows.stream()
                .map(row -> {
                    UserSummary author = users.get(row.userId());
                    String nickname = author == null
                                    || author.nickname() == null
                                    || author.nickname().isBlank()
                            ? DELETED_USER_NICKNAME
                            : author.nickname();
                    return new PublicCommentSnippet(row.commentId(), nickname, row.content());
                })
                .toList();
    }

    /** 加载待异步 AI 审核的公开正常评论（自动跳过私密或已删除作品下的评论）。 */
    @Transactional(readOnly = true)
    public Optional<CommentAuditCandidate> loadForAsyncAudit(UUID commentId) {
        Objects.requireNonNull(commentId, "commentId must not be null");
        List<CommentAuditCandidate> rows = jdbcTemplate.query(
                SELECT_CANDIDATE_SQL,
                (rs, rowNum) -> new CommentAuditCandidate(
                        rs.getObject("id", UUID.class),
                        rs.getObject("post_id", UUID.class),
                        rs.getObject("user_id", UUID.class),
                        rs.getString("content"),
                        rs.getString("status"),
                        rs.getString("audit_status")),
                commentId.toString());
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        CommentAuditCandidate candidate = rows.getFirst();
        if (!postInteractionSupport.isNonPrivateActivePost(candidate.postId())) {
            return Optional.empty();
        }
        return Optional.of(candidate);
    }

    /** 定时补偿扫描仍停留 {@code PENDING_AI} 的非私密未删评论 ID。 */
    @Transactional(readOnly = true)
    public List<UUID> findPendingAiCommentIds(Instant createdBefore, int limit) {
        Objects.requireNonNull(createdBefore, "createdBefore must not be null");
        if (limit <= 0) {
            return List.of();
        }
        Set<UUID> excludedPostIds = postInteractionSupport.findPrivateOrDeletedPostIds();
        StringBuilder sql = new StringBuilder(
                "SELECT id FROM comments WHERE audit_status = 'PENDING_AI' AND status = 'NORMAL' AND created_at < ?");
        List<Object> args = new ArrayList<>();
        args.add(createdBefore.atOffset(ZoneOffset.UTC));
        if (!excludedPostIds.isEmpty()) {
            sql.append(" AND NOT (post_id = ANY(?::uuid[]))");
            args.add(new UuidArrayArg(excludedPostIds));
        }
        sql.append(" ORDER BY created_at ASC, id ASC LIMIT ?");
        args.add(limit);
        return query(sql.toString(), args, (rs, rowNum) -> rs.getObject("id", UUID.class));
    }

    /** 原子落库异步 AI 合规裁决：严格遵循先锁作品行再锁评论行的加锁偏序，下架同步重算公开评论数。 */
    @Transactional(propagation = Propagation.MANDATORY, rollbackFor = Exception.class)
    public Optional<CommentAuditTransition> applyAiAuditDecision(
            UUID commentId, String targetAuditStatus, boolean takedown) {
        Objects.requireNonNull(commentId, "commentId must not be null");
        Objects.requireNonNull(targetAuditStatus, "targetAuditStatus must not be null");

        UUID postId = selectPostId(commentId);
        if (postId == null || !postInteractionSupport.tryLockNonPrivateActivePost(postId)) {
            return Optional.empty();
        }
        LockedCommentRow current = lockCommentRow(commentId);
        if (current == null || !"NORMAL".equals(current.status()) || !"PENDING_AI".equals(current.auditStatus())) {
            return Optional.empty();
        }
        String nextStatus = takedown ? "TAKEDOWN" : current.status();
        jdbcTemplate.update(
                "UPDATE comments SET audit_status = ?, status = ? WHERE id = ?::uuid",
                targetAuditStatus,
                nextStatus,
                commentId.toString());
        if (takedown) {
            postInteractionSupport.setCommentCount(postId, (int) exactPublicCount(postId));
        }
        return Optional.of(new CommentAuditTransition(
                postId, current.auditStatus(), targetAuditStatus, current.status(), nextStatus));
    }

    /** 统计符合筛选条件的评论复审队列条数（排除私密与已删作品下的评论及已删评论）。 */
    @Transactional(readOnly = true)
    public long countAuditQueue(String auditStatus, String keywordPattern) {
        Set<UUID> excludedPostIds = postInteractionSupport.findPrivateOrDeletedPostIds();
        List<Object> args = new ArrayList<>();
        String where = buildQueueWhere(excludedPostIds, auditStatus, keywordPattern, args);
        Long total = query("SELECT COUNT(*) FROM comments c" + where, args, (rs, rowNum) -> rs.getLong(1)).stream()
                .findFirst()
                .orElse(0L);
        return total;
    }

    /** 查询评论复审队列切片。 */
    @Transactional(readOnly = true)
    public List<CommentAuditQueueRow> listAuditQueue(String auditStatus, String keywordPattern, int limit, int offset) {
        if (limit <= 0) {
            return List.of();
        }
        Set<UUID> excludedPostIds = postInteractionSupport.findPrivateOrDeletedPostIds();
        List<Object> args = new ArrayList<>();
        String where = buildQueueWhere(excludedPostIds, auditStatus, keywordPattern, args);
        args.add(limit);
        args.add(Math.max(0, offset));
        String sql =
                """
                SELECT c.id, c.post_id, c.user_id, c.content, c.status, c.audit_status, c.created_at
                  FROM comments c
                """
                        + where
                        + " ORDER BY c.created_at DESC, c.id DESC LIMIT ? OFFSET ?";
        return query(
                sql,
                args,
                (rs, rowNum) -> new CommentAuditQueueRow(
                        rs.getObject("id", UUID.class),
                        rs.getObject("post_id", UUID.class),
                        rs.getObject("user_id", UUID.class),
                        rs.getString("content"),
                        rs.getString("status"),
                        rs.getString("audit_status"),
                        readInstant(rs, "created_at")));
    }

    /** 管理员人工复审评论：禁止复活用户自删评论（{@code DELETED}），隔离私密与已删作品并同步修正公开评论数。 */
    @Transactional(propagation = Propagation.MANDATORY, rollbackFor = Exception.class)
    public CommentAuditTransition manualReviewComment(UUID commentId, boolean approve) {
        Objects.requireNonNull(commentId, "commentId must not be null");
        UUID postId = selectPostId(commentId);
        if (postId == null || !postInteractionSupport.tryLockNonPrivateActivePost(postId)) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }
        LockedCommentRow current = lockCommentRow(commentId);
        if (current == null || "DELETED".equals(current.status())) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }
        String nextStatus = approve ? "NORMAL" : "TAKEDOWN";
        String nextAuditStatus = approve ? "MANUAL_PASSED" : "MANUAL_REJECTED";
        jdbcTemplate.update(
                "UPDATE comments SET status = ?, audit_status = ? WHERE id = ?::uuid",
                nextStatus,
                nextAuditStatus,
                commentId.toString());
        postInteractionSupport.setCommentCount(postId, (int) exactPublicCount(postId));
        return new CommentAuditTransition(postId, current.auditStatus(), nextAuditStatus, current.status(), nextStatus);
    }

    /** 批量查询评论所属作品 ID（供审核留痕列表过滤私密作品评论）。 */
    @Transactional(readOnly = true)
    public Map<UUID, UUID> findPostIdsByCommentIds(Collection<UUID> commentIds) {
        if (commentIds == null || commentIds.isEmpty()) {
            return Map.of();
        }
        Set<UUID> unique = new LinkedHashSet<>(commentIds);
        Map<UUID, UUID> result = new HashMap<>();
        jdbcTemplate.query(
                "SELECT id, post_id FROM comments WHERE id = ANY(?::uuid[])",
                (PreparedStatement ps) -> setUuidArray(ps, 1, unique),
                (ResultSet rs) -> {
                    result.put(rs.getObject("id", UUID.class), rs.getObject("post_id", UUID.class));
                });
        return Map.copyOf(result);
    }

    /** 查询指定作品集合下的全部评论 ID（供审核留痕隔离私密作品评论）。 */
    @Transactional(readOnly = true)
    public Set<UUID> findCommentIdsByPostIds(Collection<UUID> postIds) {
        if (postIds == null || postIds.isEmpty()) {
            return Set.of();
        }
        Set<UUID> unique = new LinkedHashSet<>(postIds);
        Set<UUID> result = new LinkedHashSet<>();
        jdbcTemplate.query(
                "SELECT id FROM comments WHERE post_id = ANY(?::uuid[])",
                (PreparedStatement ps) -> setUuidArray(ps, 1, unique),
                (ResultSet rs) -> {
                    result.add(rs.getObject("id", UUID.class));
                });
        return Set.copyOf(result);
    }

    private UUID selectPostId(UUID commentId) {
        List<UUID> rows = jdbcTemplate.query(
                "SELECT post_id FROM comments WHERE id = ?::uuid",
                (rs, rowNum) -> rs.getObject("post_id", UUID.class),
                commentId.toString());
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private LockedCommentRow lockCommentRow(UUID commentId) {
        List<LockedCommentRow> rows = jdbcTemplate.query(
                "SELECT status, audit_status FROM comments WHERE id = ?::uuid FOR UPDATE",
                (rs, rowNum) -> new LockedCommentRow(rs.getString("status"), rs.getString("audit_status")),
                commentId.toString());
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private long exactPublicCount(UUID postId) {
        Long counted = jdbcTemplate.queryForObject(
                CommentModerationService.EXACT_PUBLIC_COUNT_SQL, Long.class, postId.toString());
        return counted == null ? 0L : counted;
    }

    private static String buildQueueWhere(
            Set<UUID> excludedPostIds, String auditStatus, String keywordPattern, List<Object> args) {
        StringBuilder where = new StringBuilder(" WHERE c.status <> 'DELETED'");
        if (!excludedPostIds.isEmpty()) {
            where.append(" AND NOT (c.post_id = ANY(?::uuid[]))");
            args.add(new UuidArrayArg(excludedPostIds));
        }
        if (auditStatus != null) {
            where.append(" AND c.audit_status = ?");
            args.add(auditStatus);
        }
        if (keywordPattern != null) {
            where.append(" AND c.content ILIKE ? ESCAPE '\\'");
            args.add(keywordPattern);
        }
        return where.toString();
    }

    private <T> List<T> query(String sql, List<Object> args, RowMapper<T> rowMapper) {
        return jdbcTemplate.query(
                con -> {
                    PreparedStatement ps = con.prepareStatement(sql);
                    bindArgs(ps, args);
                    return ps;
                },
                rowMapper);
    }

    private static void bindArgs(PreparedStatement ps, List<Object> args) throws SQLException {
        int index = 1;
        for (Object arg : args) {
            if (arg instanceof UuidArrayArg arrayArg) {
                setUuidArray(ps, index, arrayArg.ids());
            } else {
                ps.setObject(index, arg);
            }
            index++;
        }
    }

    private static void setUuidArray(PreparedStatement ps, int index, Collection<UUID> ids) throws SQLException {
        Array array = ps.getConnection().createArrayOf("uuid", ids.toArray());
        ps.setArray(index, array);
    }

    private static Instant readInstant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private record UuidArrayArg(Set<UUID> ids) {}

    private record SnippetRow(UUID commentId, UUID userId, String content) {}

    private record LockedCommentRow(String status, String auditStatus) {}
}
