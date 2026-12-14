package com.landfall.module.post;

import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.module.social.MutualFollowDirectory;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Array;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 作品模块向互动模块暴露的跨模块访问控制、有序锁行与计数更新门面。
 *
 * <p>所有针对 {@code posts} 表的可见性判定、行锁（{@code FOR NO KEY UPDATE}）及冗余统计列更新均收口于此，
 * 消除外部模块直查或直写 {@code posts} 表。
 */
@Service
public class PostInteractionSupport {

    private static final String SELECT_ONE_COUNTER_SQL =
            """
            SELECT id, author_id, status, visibility,
                   like_count, collect_count, comment_count, rating_count, rating_avg
              FROM posts
             WHERE id = ?::uuid
            """;

    private static final String SELECT_BATCH_COUNTERS_SQL =
            """
            SELECT id, author_id, status, visibility,
                   like_count, collect_count, comment_count, rating_count, rating_avg
              FROM posts
             WHERE id = ANY(?::uuid[])
            """;

    private static final String SELECT_BATCH_COLLECTION_SQL =
            """
            SELECT id, author_id, status, visibility,
                   title, content, post_type, created_at,
                   like_count, collect_count, comment_count
              FROM posts
             WHERE id = ANY(?::uuid[])
            """;

    private static final String LOCK_SINGLE_FOR_UPDATE_SQL =
            """
            SELECT author_id, status, visibility
              FROM posts
             WHERE id = ?::uuid
             FOR NO KEY UPDATE
            """;

    private static final String LOCK_ORDERED_BATCH_SQL =
            """
            SELECT id
              FROM posts
             WHERE id = ANY(?::uuid[])
             ORDER BY id
             FOR NO KEY UPDATE
            """;

    private final JdbcTemplate jdbcTemplate;
    private final PostAccessPolicy postAccessPolicy;
    private final MutualFollowDirectory mutualFollowDirectory;

    public PostInteractionSupport(
            JdbcTemplate jdbcTemplate, PostAccessPolicy postAccessPolicy, MutualFollowDirectory mutualFollowDirectory) {
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate must not be null");
        this.postAccessPolicy = Objects.requireNonNull(postAccessPolicy, "postAccessPolicy must not be null");
        this.mutualFollowDirectory =
                Objects.requireNonNull(mutualFollowDirectory, "mutualFollowDirectory must not be null");
    }

    /** 校验当前访问者可查看指定作品并返回其计数快照；不存在或无权查看统一抛 {@code 30001}。 */
    public PostCounterView requireViewableCounts(UUID viewerId, UUID postId) {
        Objects.requireNonNull(postId, "postId must not be null");
        List<CounterRow> rows =
                jdbcTemplate.query(SELECT_ONE_COUNTER_SQL, (rs, rowNum) -> mapCounterRow(rs), postId.toString());
        if (rows.isEmpty()) {
            throw new BusinessException(ErrorCode.POST_NOT_FOUND);
        }
        CounterRow row = rows.get(0);
        if (!canViewSingle(viewerId, row.authorId(), row.status(), row.visibility())) {
            throw new BusinessException(ErrorCode.POST_NOT_FOUND);
        }
        return row.view();
    }

    /** 批量返回候选作品中对当前访问者可见的作品计数快照（不可见或不存在的 ID 自动剔除）。 */
    public Map<UUID, PostCounterView> findViewableCounts(UUID viewerId, Collection<UUID> postIds) {
        Objects.requireNonNull(postIds, "postIds must not be null");
        if (postIds.isEmpty()) {
            return Map.of();
        }
        Set<UUID> uniqueIds = new LinkedHashSet<>(postIds);
        List<CounterRow> rows = jdbcTemplate.query(
                SELECT_BATCH_COUNTERS_SQL,
                (PreparedStatement ps) -> setUuidArray(ps, 1, uniqueIds),
                (rs, rowNum) -> mapCounterRow(rs));
        Set<UUID> mutualAuthors = resolveMutualAuthors(
                viewerId,
                rows.stream()
                        .filter(r -> "FRIENDS".equals(r.visibility()))
                        .map(CounterRow::authorId)
                        .toList());
        String viewer = toViewerString(viewerId);
        Map<UUID, PostCounterView> result = new HashMap<>();
        for (CounterRow row : rows) {
            if (postAccessPolicy.canView(
                    viewer,
                    row.authorId().toString(),
                    row.status(),
                    row.visibility(),
                    mutualAuthors.contains(row.authorId()))) {
                result.put(row.view().postId(), row.view());
            }
        }
        return Map.copyOf(result);
    }

    /** 批量过滤出候选作品中对当前访问者可见的 ID 集合（供推荐标签权重等去侧信道过滤复用）。 */
    public Set<UUID> filterViewablePostIds(UUID viewerId, Collection<UUID> postIds) {
        return findViewableCounts(viewerId, postIds).keySet();
    }

    /** 批量返回「我的收藏」当前页中对访问者仍可见的作品摘要；不可见或已删作品不出现在返回 Map 中。 */
    public Map<UUID, CollectedPostSummary> findViewableCollectionSummaries(UUID viewerId, Collection<UUID> postIds) {
        Objects.requireNonNull(postIds, "postIds must not be null");
        if (postIds.isEmpty()) {
            return Map.of();
        }
        Set<UUID> uniqueIds = new LinkedHashSet<>(postIds);
        List<CollectionRow> rows = jdbcTemplate.query(
                SELECT_BATCH_COLLECTION_SQL,
                (PreparedStatement ps) -> setUuidArray(ps, 1, uniqueIds),
                (rs, rowNum) -> mapCollectionRow(rs));
        Set<UUID> mutualAuthors = resolveMutualAuthors(
                viewerId,
                rows.stream()
                        .filter(r -> "FRIENDS".equals(r.visibility()))
                        .map(CollectionRow::authorId)
                        .toList());
        String viewer = toViewerString(viewerId);
        Map<UUID, CollectedPostSummary> result = new HashMap<>();
        for (CollectionRow row : rows) {
            if (postAccessPolicy.canView(
                    viewer,
                    row.authorId().toString(),
                    row.status(),
                    row.visibility(),
                    mutualAuthors.contains(row.authorId()))) {
                result.put(row.summary().postId(), row.summary());
            }
        }
        return Map.copyOf(result);
    }

    /**
     * 在当前写事务内锁定目标作品行（{@code FOR NO KEY UPDATE}）并校验可互动（{@code PUBLISHED + canView}），
     * 返回作品作者 ID（供禁止作者自评等规则使用）；不存在或不可互动统一抛 {@code 30001}。
     */
    @Transactional(propagation = Propagation.MANDATORY, rollbackFor = Exception.class)
    public UUID lockInteractablePost(UUID viewerId, UUID postId) {
        Objects.requireNonNull(postId, "postId must not be null");
        LockedAccessRow row = lockSingleRow(postId);
        if (row == null || !canInteractSingle(viewerId, row.authorId(), row.status(), row.visibility())) {
            throw new BusinessException(ErrorCode.POST_NOT_FOUND);
        }
        return row.authorId();
    }

    /**
     * 取消收藏专用行锁：锁定存在物理行的作品并返回当前访问者是否满足 {@code canInteract}；物理行不存在抛 {@code 30001}。
     */
    @Transactional(propagation = Propagation.MANDATORY, rollbackFor = Exception.class)
    public boolean lockPostForCollectRemoval(UUID viewerId, UUID postId) {
        Objects.requireNonNull(postId, "postId must not be null");
        LockedAccessRow row = lockSingleRow(postId);
        if (row == null) {
            throw new BusinessException(ErrorCode.POST_NOT_FOUND);
        }
        return canInteractSingle(viewerId, row.authorId(), row.status(), row.visibility());
    }

    /** 后台评论治理校验：判断作品是否存在且非 {@code PRIVATE} 私密态。 */
    public boolean isNonPrivatePost(UUID postId) {
        Objects.requireNonNull(postId, "postId must not be null");
        List<Integer> rows = jdbcTemplate.query(
                "SELECT 1 FROM posts WHERE id = ?::uuid AND visibility <> 'PRIVATE'",
                (rs, rowNum) -> 1,
                postId.toString());
        return !rows.isEmpty();
    }

    /** 审核队列校验：判断作品是否存在、未删除且非 {@code PRIVATE} 私密态。 */
    public boolean isNonPrivateActivePost(UUID postId) {
        Objects.requireNonNull(postId, "postId must not be null");
        List<Integer> rows = jdbcTemplate.query(
                "SELECT 1 FROM posts WHERE id = ?::uuid AND visibility <> 'PRIVATE' AND status <> 'DELETED'",
                (rs, rowNum) -> 1,
                postId.toString());
        return !rows.isEmpty();
    }

    /** 返回全库当前处于 {@code PRIVATE} 私密态的作品 ID 集合，供后台评论列表隔离私密作品评论。 */
    public Set<UUID> findPrivatePostIds() {
        return Set.copyOf(jdbcTemplate.query(
                "SELECT id FROM posts WHERE visibility = 'PRIVATE'", (rs, rowNum) -> rs.getObject("id", UUID.class)));
    }

    /** 返回全库当前处于 {@code PRIVATE} 或 {@code DELETED} 的作品 ID 集合，供审核队列过滤。 */
    public Set<UUID> findPrivateOrDeletedPostIds() {
        return Set.copyOf(jdbcTemplate.query(
                "SELECT id FROM posts WHERE visibility = 'PRIVATE' OR status = 'DELETED'",
                (rs, rowNum) -> rs.getObject("id", UUID.class)));
    }

    /** 后台评论下架/恢复前锁定所属作品并确认其非 {@code PRIVATE}；私密或不存在返回 {@code false}。 */
    @Transactional(propagation = Propagation.MANDATORY, rollbackFor = Exception.class)
    public boolean tryLockNonPrivatePost(UUID postId) {
        Objects.requireNonNull(postId, "postId must not be null");
        List<Integer> rows = jdbcTemplate.query(
                "SELECT 1 FROM posts WHERE id = ?::uuid AND visibility <> 'PRIVATE' FOR NO KEY UPDATE",
                (rs, rowNum) -> 1,
                postId.toString());
        return !rows.isEmpty();
    }

    /** 评论人工/AI 复审前锁定所属作品并确认其非 {@code PRIVATE} 且未软删。 */
    @Transactional(propagation = Propagation.MANDATORY, rollbackFor = Exception.class)
    public boolean tryLockNonPrivateActivePost(UUID postId) {
        Objects.requireNonNull(postId, "postId must not be null");
        List<Integer> rows = jdbcTemplate.query(
                "SELECT 1 FROM posts WHERE id = ?::uuid AND visibility <> 'PRIVATE' AND status <> 'DELETED' FOR NO KEY UPDATE",
                (rs, rowNum) -> 1,
                postId.toString());
        return !rows.isEmpty();
    }

    /** 按作品 UUID 升序批量加 {@code FOR NO KEY UPDATE} 行锁，保证跨多作品清理与回算无死锁环。 */
    @Transactional(propagation = Propagation.MANDATORY, rollbackFor = Exception.class)
    public void lockPostsInOrder(Collection<UUID> postIds) {
        Objects.requireNonNull(postIds, "postIds must not be null");
        if (postIds.isEmpty()) {
            return;
        }
        List<UUID> sorted = postIds.stream()
                .filter(Objects::nonNull)
                .distinct()
                .sorted(Comparator.comparing(UUID::toString))
                .toList();
        if (sorted.isEmpty()) {
            return;
        }
        jdbcTemplate.query(
                LOCK_ORDERED_BATCH_SQL,
                (PreparedStatement ps) -> setUuidArray(ps, 1, sorted),
                (rs, rowNum) -> rs.getObject("id", UUID.class));
    }

    @Transactional(propagation = Propagation.MANDATORY, rollbackFor = Exception.class)
    public void addLikeCount(UUID postId, int delta) {
        Objects.requireNonNull(postId, "postId must not be null");
        if (delta == 0) {
            return;
        }
        jdbcTemplate.update(
                "UPDATE posts SET like_count = GREATEST(like_count + ?, 0) WHERE id = ?::uuid",
                delta,
                postId.toString());
    }

    @Transactional(propagation = Propagation.MANDATORY, rollbackFor = Exception.class)
    public void addCollectCount(UUID postId, int delta) {
        Objects.requireNonNull(postId, "postId must not be null");
        if (delta == 0) {
            return;
        }
        jdbcTemplate.update(
                "UPDATE posts SET collect_count = GREATEST(collect_count + ?, 0) WHERE id = ?::uuid",
                delta,
                postId.toString());
    }

    @Transactional(propagation = Propagation.MANDATORY, rollbackFor = Exception.class)
    public void setCommentCount(UUID postId, int exactPublicCount) {
        Objects.requireNonNull(postId, "postId must not be null");
        jdbcTemplate.update(
                "UPDATE posts SET comment_count = GREATEST(?, 0) WHERE id = ?::uuid",
                exactPublicCount,
                postId.toString());
    }

    @Transactional(propagation = Propagation.MANDATORY, rollbackFor = Exception.class)
    public void setRatingAggregate(UUID postId, long ratingSum, long ratingCount) {
        Objects.requireNonNull(postId, "postId must not be null");
        long safeCount = Math.max(0L, ratingCount);
        long safeSum = safeCount == 0L ? 0L : Math.max(0L, ratingSum);
        BigDecimal avg = safeCount == 0L
                ? BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP)
                : BigDecimal.valueOf(safeSum).divide(BigDecimal.valueOf(safeCount), 2, RoundingMode.HALF_UP);
        jdbcTemplate.update(
                "UPDATE posts SET rating_sum = ?, rating_count = ?, rating_avg = ? WHERE id = ?::uuid",
                Math.toIntExact(safeSum),
                Math.toIntExact(safeCount),
                avg,
                postId.toString());
    }

    private LockedAccessRow lockSingleRow(UUID postId) {
        List<LockedAccessRow> rows = jdbcTemplate.query(
                LOCK_SINGLE_FOR_UPDATE_SQL,
                (rs, rowNum) -> new LockedAccessRow(
                        rs.getObject("author_id", UUID.class), rs.getString("status"), rs.getString("visibility")),
                postId.toString());
        return rows.isEmpty() ? null : rows.get(0);
    }

    private boolean canViewSingle(UUID viewerId, UUID authorId, String status, String visibility) {
        boolean mutual = "FRIENDS".equals(visibility)
                && viewerId != null
                && !viewerId.equals(authorId)
                && mutualFollowDirectory.isMutualFollow(viewerId, authorId);
        return postAccessPolicy.canView(toViewerString(viewerId), authorId.toString(), status, visibility, mutual);
    }

    private boolean canInteractSingle(UUID viewerId, UUID authorId, String status, String visibility) {
        boolean mutual = "FRIENDS".equals(visibility)
                && viewerId != null
                && !viewerId.equals(authorId)
                && mutualFollowDirectory.isMutualFollow(viewerId, authorId);
        return postAccessPolicy.canInteract(toViewerString(viewerId), authorId.toString(), status, visibility, mutual);
    }

    private Set<UUID> resolveMutualAuthors(UUID viewerId, List<UUID> friendAuthorCandidates) {
        if (viewerId == null || friendAuthorCandidates.isEmpty()) {
            return Set.of();
        }
        Set<UUID> candidates = new HashSet<>(friendAuthorCandidates);
        candidates.remove(viewerId);
        if (candidates.isEmpty()) {
            return Set.of();
        }
        return mutualFollowDirectory.findMutualFollows(viewerId, candidates);
    }

    private static void setUuidArray(PreparedStatement ps, int index, Collection<UUID> ids) throws SQLException {
        Array array = ps.getConnection().createArrayOf("uuid", ids.toArray());
        ps.setArray(index, array);
    }

    private static String toViewerString(UUID viewerId) {
        return viewerId == null ? null : viewerId.toString();
    }

    private static CounterRow mapCounterRow(ResultSet rs) throws SQLException {
        UUID id = rs.getObject("id", UUID.class);
        PostCounterView view = new PostCounterView(
                id,
                rs.getInt("like_count"),
                rs.getInt("collect_count"),
                rs.getInt("comment_count"),
                rs.getInt("rating_count"),
                rs.getBigDecimal("rating_avg"));
        return new CounterRow(
                rs.getObject("author_id", UUID.class), rs.getString("status"), rs.getString("visibility"), view);
    }

    private static CollectionRow mapCollectionRow(ResultSet rs) throws SQLException {
        UUID id = rs.getObject("id", UUID.class);
        OffsetDateTime createdAt = rs.getObject("created_at", OffsetDateTime.class);
        CollectedPostSummary summary = new CollectedPostSummary(
                id,
                rs.getString("title"),
                rs.getString("content"),
                rs.getString("post_type"),
                createdAt == null ? null : createdAt.toInstant(),
                rs.getInt("like_count"),
                rs.getInt("collect_count"),
                rs.getInt("comment_count"));
        return new CollectionRow(
                rs.getObject("author_id", UUID.class), rs.getString("status"), rs.getString("visibility"), summary);
    }

    private record LockedAccessRow(UUID authorId, String status, String visibility) {}

    private record CounterRow(UUID authorId, String status, String visibility, PostCounterView view) {}

    private record CollectionRow(UUID authorId, String status, String visibility, CollectedPostSummary summary) {}
}
