package com.landfall.module.post;

import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.module.auth.UserDirectory;
import com.landfall.module.auth.UserSummary;
import com.landfall.module.social.MutualFollowDirectory;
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
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 作品模块向 {@code module.ai} 暴露的跨模块门面：覆盖可见性校验后的作品总结素材读取、
 * 异步 AI 审核读写与状态流转、后台复审队列检索与人工裁决。
 *
 * <p>严格隔离 {@code PRIVATE} 私密作品与 {@code DELETED} 逻辑删除作品，后台复审与 AI 审核均只触碰非私密有效作品，
 * 驳回下架只修改 {@code status = 'TAKEDOWN'} 与 {@code audit_status}，绝不覆盖作者原有的 {@code visibility}。
 */
@Service
public class PostAiSupport {

    private static final String DELETED_USER_NICKNAME = "已注销用户";

    private static final String SELECT_SUMMARY_SQL =
            """
            SELECT id, author_id, title, content, post_type, visibility, status
              FROM posts
             WHERE id = ?::uuid
            """;

    private static final String SELECT_AUDIT_CANDIDATE_SQL =
            """
            SELECT id, author_id, title, content, status, visibility, audit_status, updated_at
              FROM posts
             WHERE id = ?::uuid
               AND visibility <> 'PRIVATE'
               AND status <> 'DELETED'
               AND audit_status = 'PENDING_AI'
            """;

    private static final String SELECT_PENDING_AI_IDS_SQL =
            """
            SELECT id
              FROM posts
             WHERE audit_status = 'PENDING_AI'
               AND visibility <> 'PRIVATE'
               AND status <> 'DELETED'
               AND updated_at < ?
             ORDER BY updated_at ASC, id ASC
             LIMIT ?
            """;

    private static final String LOCK_FOR_AI_AUDIT_SQL =
            """
            SELECT status, audit_status, updated_at
              FROM posts
             WHERE id = ?::uuid
               AND visibility <> 'PRIVATE'
               AND status <> 'DELETED'
               AND audit_status = 'PENDING_AI'
             FOR NO KEY UPDATE
            """;

    private static final String LOCK_FOR_MANUAL_REVIEW_SQL =
            """
            SELECT status, audit_status
              FROM posts
             WHERE id = ?::uuid
               AND visibility <> 'PRIVATE'
               AND status <> 'DELETED'
             FOR NO KEY UPDATE
            """;

    private static final String SELECT_POST_TAGS_SQL =
            """
            SELECT t.name
              FROM post_tags pt
              JOIN tags t ON t.id = pt.tag_id
             WHERE pt.post_id = ?::uuid
             ORDER BY t.name
            """;

    private final JdbcTemplate jdbcTemplate;
    private final PostAccessPolicy postAccessPolicy;
    private final MutualFollowDirectory mutualFollowDirectory;
    private final UserDirectory userDirectory;

    public PostAiSupport(
            JdbcTemplate jdbcTemplate,
            PostAccessPolicy postAccessPolicy,
            MutualFollowDirectory mutualFollowDirectory,
            UserDirectory userDirectory) {
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate must not be null");
        this.postAccessPolicy = Objects.requireNonNull(postAccessPolicy, "postAccessPolicy must not be null");
        this.mutualFollowDirectory =
                Objects.requireNonNull(mutualFollowDirectory, "mutualFollowDirectory must not be null");
        this.userDirectory = Objects.requireNonNull(userDirectory, "userDirectory must not be null");
    }

    /** 读取 AI 详情总结所需的作品素材；先经过 {@link PostAccessPolicy#canView}，无权或不存在统一抛 {@code 30001}。 */
    @Transactional(readOnly = true)
    public PostAiSummarySource loadForSummary(UUID viewerId, UUID postId) {
        Objects.requireNonNull(postId, "postId must not be null");
        List<SummaryRow> rows = jdbcTemplate.query(
                SELECT_SUMMARY_SQL,
                (rs, rowNum) -> new SummaryRow(
                        rs.getObject("id", UUID.class),
                        rs.getObject("author_id", UUID.class),
                        rs.getString("title"),
                        rs.getString("content"),
                        rs.getString("post_type"),
                        rs.getString("visibility"),
                        rs.getString("status")),
                postId.toString());
        if (rows.isEmpty()) {
            throw new BusinessException(ErrorCode.POST_NOT_FOUND);
        }
        SummaryRow row = rows.getFirst();
        boolean mutualFollow = mutualFollowDirectory.isMutualFollow(viewerId, row.authorId());
        String viewerParam = viewerId == null ? null : viewerId.toString();
        if (!postAccessPolicy.canView(
                viewerParam, row.authorId().toString(), row.status(), row.visibility(), mutualFollow)) {
            throw new BusinessException(ErrorCode.POST_NOT_FOUND);
        }
        UserSummary author = userDirectory.findAllByIds(List.of(row.authorId())).get(row.authorId());
        if (author == null) {
            throw new BusinessException(ErrorCode.POST_NOT_FOUND);
        }
        String nickname =
                (author.nickname() == null || author.nickname().isBlank()) ? DELETED_USER_NICKNAME : author.nickname();
        return new PostAiSummarySource(
                row.postId(), row.title(), row.content(), row.postType(), loadTagNames(postId), nickname);
    }

    /** 加载待异步 AI 合规复查的非私密有效作品。 */
    @Transactional(readOnly = true)
    public Optional<PostAuditCandidate> loadForAsyncAudit(UUID postId) {
        Objects.requireNonNull(postId, "postId must not be null");
        List<CandidateRow> rows = jdbcTemplate.query(
                SELECT_AUDIT_CANDIDATE_SQL,
                (rs, rowNum) -> new CandidateRow(
                        rs.getObject("id", UUID.class),
                        rs.getObject("author_id", UUID.class),
                        rs.getString("title"),
                        rs.getString("content"),
                        rs.getString("status"),
                        rs.getString("visibility"),
                        rs.getString("audit_status"),
                        readInstant(rs, "updated_at")),
                postId.toString());
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        CandidateRow row = rows.getFirst();
        return Optional.of(new PostAuditCandidate(
                row.postId(),
                row.authorId(),
                row.title(),
                row.content(),
                loadTagNames(row.postId()),
                row.status(),
                row.visibility(),
                row.auditStatus(),
                row.updatedAt()));
    }

    /** 定时补偿扫描仍停留 {@code PENDING_AI} 的非私密未删作品 ID。 */
    @Transactional(readOnly = true)
    public List<UUID> findPendingAiPostIds(Instant updatedBefore, int limit) {
        Objects.requireNonNull(updatedBefore, "updatedBefore must not be null");
        if (limit <= 0) {
            return List.of();
        }
        return jdbcTemplate.query(
                SELECT_PENDING_AI_IDS_SQL,
                (rs, rowNum) -> rs.getObject("id", UUID.class),
                updatedBefore.atOffset(ZoneOffset.UTC),
                limit);
    }

    /** 原子落库异步 AI 合规裁决：校验行版本未被编辑覆盖且仍为 {@code PENDING_AI}，不改动 {@code visibility}。 */
    @Transactional(propagation = Propagation.MANDATORY, rollbackFor = Exception.class)
    public Optional<PostAuditTransition> applyAiAuditDecision(
            UUID postId, Instant expectedUpdatedAt, String targetAuditStatus, boolean takedown) {
        Objects.requireNonNull(postId, "postId must not be null");
        Objects.requireNonNull(expectedUpdatedAt, "expectedUpdatedAt must not be null");
        Objects.requireNonNull(targetAuditStatus, "targetAuditStatus must not be null");

        List<LockedAiRow> locked = jdbcTemplate.query(
                LOCK_FOR_AI_AUDIT_SQL,
                (rs, rowNum) -> new LockedAiRow(
                        rs.getString("status"), rs.getString("audit_status"), readInstant(rs, "updated_at")),
                postId.toString());
        if (locked.isEmpty()) {
            return Optional.empty();
        }
        LockedAiRow current = locked.getFirst();
        if (!expectedUpdatedAt.equals(current.updatedAt())) {
            return Optional.empty();
        }
        String nextStatus = takedown ? "TAKEDOWN" : current.status();
        jdbcTemplate.update(
                "UPDATE posts SET audit_status = ?, status = ?, updated_at = now() WHERE id = ?::uuid",
                targetAuditStatus,
                nextStatus,
                postId.toString());
        return Optional.of(
                new PostAuditTransition(current.auditStatus(), targetAuditStatus, current.status(), nextStatus));
    }

    /** 统计符合筛选条件的非私密未删作品总数（供审核队列分页）。 */
    @Transactional(readOnly = true)
    public long countAuditQueue(String auditStatus, String keywordPattern) {
        List<Object> params = new ArrayList<>();
        String where = buildQueueWhere(auditStatus, keywordPattern, params);
        Long total = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM posts p" + where, Long.class, params.toArray());
        return total == null ? 0L : total;
    }

    /** 查询非私密未删作品审核队列切片。 */
    @Transactional(readOnly = true)
    public List<PostAuditQueueRow> listAuditQueue(String auditStatus, String keywordPattern, int limit, int offset) {
        if (limit <= 0) {
            return List.of();
        }
        List<Object> params = new ArrayList<>();
        String where = buildQueueWhere(auditStatus, keywordPattern, params);
        params.add(limit);
        params.add(Math.max(0, offset));
        String sql =
                """
                SELECT p.id, p.author_id, p.title, p.content, p.post_type,
                       p.status, p.visibility, p.audit_status, p.created_at
                  FROM posts p
                """
                        + where
                        + " ORDER BY p.created_at DESC, p.id DESC LIMIT ? OFFSET ?";
        return jdbcTemplate.query(
                sql,
                (rs, rowNum) -> new PostAuditQueueRow(
                        rs.getObject("id", UUID.class),
                        rs.getObject("author_id", UUID.class),
                        rs.getString("title"),
                        rs.getString("content"),
                        rs.getString("post_type"),
                        rs.getString("status"),
                        rs.getString("visibility"),
                        rs.getString("audit_status"),
                        readInstant(rs, "created_at")),
                params.toArray());
    }

    /** 管理员人工复审作品：保留作者原 {@code visibility}；私密或已删除作品返回 {@code 30001}。 */
    @Transactional(propagation = Propagation.MANDATORY, rollbackFor = Exception.class)
    public PostAuditTransition manualReviewPost(UUID postId, boolean approve) {
        Objects.requireNonNull(postId, "postId must not be null");
        List<LockedManualRow> locked = jdbcTemplate.query(
                LOCK_FOR_MANUAL_REVIEW_SQL,
                (rs, rowNum) -> new LockedManualRow(rs.getString("status"), rs.getString("audit_status")),
                postId.toString());
        if (locked.isEmpty()) {
            throw new BusinessException(ErrorCode.POST_NOT_FOUND);
        }
        LockedManualRow current = locked.getFirst();
        String nextStatus = approve ? "PUBLISHED" : "TAKEDOWN";
        String nextAuditStatus = approve ? "MANUAL_PASSED" : "MANUAL_REJECTED";
        jdbcTemplate.update(
                "UPDATE posts SET status = ?, audit_status = ?, updated_at = now() WHERE id = ?::uuid",
                nextStatus,
                nextAuditStatus,
                postId.toString());
        return new PostAuditTransition(current.auditStatus(), nextAuditStatus, current.status(), nextStatus);
    }

    /** 返回全库处于 {@code PRIVATE} 的作品 ID 集合（供审核留痕列表过滤私密隔离）。 */
    @Transactional(readOnly = true)
    public Set<UUID> findPrivatePostIds() {
        return Set.copyOf(jdbcTemplate.query(
                "SELECT id FROM posts WHERE visibility = 'PRIVATE'", (rs, rowNum) -> rs.getObject("id", UUID.class)));
    }

    /** 批量回填非私密作品标题（供评论复审队列展示所属作品上下文）。 */
    @Transactional(readOnly = true)
    public Map<UUID, String> findTitlesByIds(Collection<UUID> postIds) {
        if (postIds == null || postIds.isEmpty()) {
            return Map.of();
        }
        Set<UUID> unique = new LinkedHashSet<>(postIds);
        Map<UUID, String> result = new HashMap<>();
        jdbcTemplate.query(
                "SELECT id, title FROM posts WHERE id = ANY(?::uuid[]) AND visibility <> 'PRIVATE'",
                (PreparedStatement ps) -> {
                    Array array = ps.getConnection().createArrayOf("uuid", unique.toArray());
                    ps.setArray(1, array);
                },
                (ResultSet rs) -> {
                    result.put(rs.getObject("id", UUID.class), rs.getString("title"));
                });
        return Map.copyOf(result);
    }

    private List<String> loadTagNames(UUID postId) {
        return jdbcTemplate.query(SELECT_POST_TAGS_SQL, (rs, rowNum) -> rs.getString("name"), postId.toString());
    }

    private static String buildQueueWhere(String auditStatus, String keywordPattern, List<Object> params) {
        StringBuilder where = new StringBuilder(" WHERE p.visibility <> 'PRIVATE' AND p.status <> 'DELETED'");
        if (auditStatus != null) {
            where.append(" AND p.audit_status = ?");
            params.add(auditStatus);
        }
        if (keywordPattern != null) {
            where.append(" AND (p.title ILIKE ? ESCAPE '\\' OR COALESCE(p.content, '') ILIKE ? ESCAPE '\\')");
            params.add(keywordPattern);
            params.add(keywordPattern);
        }
        return where.toString();
    }

    private static Instant readInstant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private record SummaryRow(
            UUID postId,
            UUID authorId,
            String title,
            String content,
            String postType,
            String visibility,
            String status) {}

    private record CandidateRow(
            UUID postId,
            UUID authorId,
            String title,
            String content,
            String status,
            String visibility,
            String auditStatus,
            Instant updatedAt) {}

    private record LockedAiRow(String status, String auditStatus, Instant updatedAt) {}

    private record LockedManualRow(String status, String auditStatus) {}
}
