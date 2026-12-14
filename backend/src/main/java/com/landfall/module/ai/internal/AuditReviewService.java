package com.landfall.module.ai.internal;

import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.common.api.PageQuery;
import com.landfall.common.api.PageResult;
import com.landfall.common.api.PaginationProperties;
import com.landfall.common.persistence.SqlPatterns;
import com.landfall.module.ai.AuditTargetType;
import com.landfall.module.auth.UserDirectory;
import com.landfall.module.auth.UserSummary;
import com.landfall.module.auth.UserWriteGuard;
import com.landfall.module.interaction.CommentAiSupport;
import com.landfall.module.interaction.CommentAuditQueueRow;
import com.landfall.module.interaction.CommentAuditTransition;
import com.landfall.module.post.PostAiSupport;
import com.landfall.module.post.PostAuditQueueRow;
import com.landfall.module.post.PostAuditTransition;
import java.sql.Array;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 管理后台内容复审队列与人工裁决服务。
 *
 * <p>严格遵守隐私隔离与权限正交：队列与留痕完全排除 {@code PRIVATE} 私密作品及其下属评论，
 * 复审驳回下架只修改 {@code status = 'TAKEDOWN'} 与 {@code audit_status = 'MANUAL_REJECTED'}，
 * 绝不覆盖作品原有 {@code visibility}；复审通过时恢复为 {@code PUBLISHED} / {@code NORMAL} 并重算评论计数。
 */
@Service
class AuditReviewService {

    private static final String DELETED_USER_NICKNAME = "已注销用户";
    private static final int MAX_COMBINED_SCAN = 1000;

    private final PostAiSupport postAiSupport;
    private final CommentAiSupport commentAiSupport;
    private final UserDirectory userDirectory;
    private final UserWriteGuard userWriteGuard;
    private final AuditRecordMapper auditRecordMapper;
    private final PaginationProperties paginationProperties;
    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;

    AuditReviewService(
            PostAiSupport postAiSupport,
            CommentAiSupport commentAiSupport,
            UserDirectory userDirectory,
            UserWriteGuard userWriteGuard,
            AuditRecordMapper auditRecordMapper,
            PaginationProperties paginationProperties,
            JdbcTemplate jdbcTemplate,
            TransactionTemplate transactionTemplate) {
        this.postAiSupport = postAiSupport;
        this.commentAiSupport = commentAiSupport;
        this.userDirectory = userDirectory;
        this.userWriteGuard = userWriteGuard;
        this.auditRecordMapper = auditRecordMapper;
        this.paginationProperties = paginationProperties;
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = transactionTemplate;
    }

    @Transactional(readOnly = true)
    PageResult<AuditQueueItemResp> listQueue(
            AuditTargetType targetType, String rawAuditStatus, String keyword, Integer page, Integer pageSize) {
        PageQuery pageQuery = paginationProperties.resolve(page, pageSize);
        String auditStatus = normalizeAuditStatus(rawAuditStatus);
        String keywordPattern = SqlPatterns.containsIlike(keyword);

        if (targetType == AuditTargetType.POST) {
            return pagePostsOnly(auditStatus, keywordPattern, pageQuery);
        }
        if (targetType == AuditTargetType.COMMENT) {
            return pageCommentsOnly(auditStatus, keywordPattern, pageQuery);
        }
        return pageCombined(auditStatus, keywordPattern, pageQuery);
    }

    void review(UUID operatorId, AuditTargetType targetType, UUID targetId, boolean approve, String rawReason) {
        Objects.requireNonNull(operatorId, "operatorId must not be null");
        Objects.requireNonNull(targetType, "targetType must not be null");
        Objects.requireNonNull(targetId, "targetId must not be null");

        String reason = normalizeDecisionReason(approve, rawReason);
        String action = approve ? "PASS" : "REJECT";

        transactionTemplate.executeWithoutResult(status -> {
            // 先对操作员加 FOR SHARE 锁再锁 posts/comments，维持全局无环锁偏序 sys_user -> posts -> comments。
            userWriteGuard.lockActiveActor(operatorId);
            if (targetType == AuditTargetType.POST) {
                PostAuditTransition tr = postAiSupport.manualReviewPost(targetId, approve);
                auditRecordMapper.insert(AuditRecordEntity.create(
                        "POST",
                        targetId,
                        "MANUAL",
                        action,
                        tr.fromAuditStatus(),
                        tr.toAuditStatus(),
                        tr.fromStatus(),
                        tr.toStatus(),
                        reason,
                        operatorId,
                        null));
            } else {
                CommentAuditTransition tr = commentAiSupport.manualReviewComment(targetId, approve);
                auditRecordMapper.insert(AuditRecordEntity.create(
                        "COMMENT",
                        targetId,
                        "MANUAL",
                        action,
                        tr.fromAuditStatus(),
                        tr.toAuditStatus(),
                        tr.fromStatus(),
                        tr.toStatus(),
                        reason,
                        operatorId,
                        null));
            }
        });
    }

    @Transactional(readOnly = true)
    PageResult<AuditRecordResp> listRecords(
            AuditTargetType targetType, UUID targetId, String rawDecisionSource, Integer page, Integer pageSize) {
        PageQuery pageQuery = paginationProperties.resolve(page, pageSize);
        String decisionSource = normalizeDecisionSource(rawDecisionSource);

        Set<UUID> privatePostIds = postAiSupport.findPrivatePostIds();
        Set<UUID> privateCommentIds =
                privatePostIds.isEmpty() ? Set.of() : commentAiSupport.findCommentIdsByPostIds(privatePostIds);

        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder(" WHERE TRUE");
        if (!privatePostIds.isEmpty()) {
            where.append(" AND NOT (target_type = 'POST' AND target_id = ANY(?::uuid[]))");
            args.add(new UuidArrayArg(privatePostIds));
        }
        if (!privateCommentIds.isEmpty()) {
            where.append(" AND NOT (target_type = 'COMMENT' AND target_id = ANY(?::uuid[]))");
            args.add(new UuidArrayArg(privateCommentIds));
        }
        if (targetType != null) {
            where.append(" AND target_type = ?");
            args.add(targetType.name());
        }
        if (targetId != null) {
            where.append(" AND target_id = ?::uuid");
            args.add(targetId.toString());
        }
        if (decisionSource != null) {
            where.append(" AND decision_source = ?");
            args.add(decisionSource);
        }

        Long totalCount =
                query("SELECT COUNT(*) FROM audit_records" + where, args, (rs, rowNum) -> rs.getLong(1)).stream()
                        .findFirst()
                        .orElse(0L);
        if (totalCount == 0L) {
            return PageResult.of(List.of(), pageQuery, 0L);
        }

        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(pageQuery.pageSize());
        pageArgs.add(pageQuery.offset());
        String sql =
                """
                SELECT id, target_type, target_id, decision_source, action,
                       from_audit_status, to_audit_status, from_content_status, to_content_status,
                       reason, operator_id, model_name, created_at
                  FROM audit_records
                """
                        + where
                        + " ORDER BY created_at DESC, id DESC LIMIT ? OFFSET ?";
        List<RecordRow> rows = query(sql, pageArgs, AuditReviewService::mapRecordRow);

        Set<UUID> operatorIds = new LinkedHashSet<>();
        for (RecordRow row : rows) {
            if (row.operatorId() != null) {
                operatorIds.add(row.operatorId());
            }
        }
        Map<UUID, UserSummary> operators = operatorIds.isEmpty() ? Map.of() : userDirectory.findAllByIds(operatorIds);
        List<AuditRecordResp> items = rows.stream()
                .map(row -> {
                    String operatorNickname = null;
                    if (row.operatorId() != null) {
                        UserSummary op = operators.get(row.operatorId());
                        operatorNickname = op == null ? DELETED_USER_NICKNAME : op.nickname();
                    }
                    return new AuditRecordResp(
                            row.id(),
                            AuditTargetType.valueOf(row.targetType()),
                            row.targetId(),
                            row.decisionSource(),
                            row.action(),
                            row.fromAuditStatus(),
                            row.toAuditStatus(),
                            row.fromContentStatus(),
                            row.toContentStatus(),
                            row.reason(),
                            row.operatorId(),
                            operatorNickname,
                            row.modelName(),
                            row.createdAt());
                })
                .toList();
        return PageResult.of(items, pageQuery, totalCount);
    }

    private PageResult<AuditQueueItemResp> pagePostsOnly(
            String auditStatus, String keywordPattern, PageQuery pageQuery) {
        long total = postAiSupport.countAuditQueue(auditStatus, keywordPattern);
        if (total == 0L) {
            return PageResult.of(List.of(), pageQuery, 0L);
        }
        List<PostAuditQueueRow> rows = postAiSupport.listAuditQueue(
                auditStatus, keywordPattern, pageQuery.pageSize(), Math.toIntExact(pageQuery.offset()));
        List<QueueCandidate> candidates =
                rows.stream().map(QueueCandidate::fromPost).toList();
        return PageResult.of(enrichQueueItems(candidates), pageQuery, total);
    }

    private PageResult<AuditQueueItemResp> pageCommentsOnly(
            String auditStatus, String keywordPattern, PageQuery pageQuery) {
        long total = commentAiSupport.countAuditQueue(auditStatus, keywordPattern);
        if (total == 0L) {
            return PageResult.of(List.of(), pageQuery, 0L);
        }
        List<CommentAuditQueueRow> rows = commentAiSupport.listAuditQueue(
                auditStatus, keywordPattern, pageQuery.pageSize(), Math.toIntExact(pageQuery.offset()));
        List<QueueCandidate> candidates =
                rows.stream().map(QueueCandidate::fromComment).toList();
        return PageResult.of(enrichQueueItems(candidates), pageQuery, total);
    }

    private PageResult<AuditQueueItemResp> pageCombined(
            String auditStatus, String keywordPattern, PageQuery pageQuery) {
        long postTotal = postAiSupport.countAuditQueue(auditStatus, keywordPattern);
        long commentTotal = commentAiSupport.countAuditQueue(auditStatus, keywordPattern);
        long total = postTotal + commentTotal;
        if (total == 0L) {
            return PageResult.of(List.of(), pageQuery, 0L);
        }
        int offset = Math.toIntExact(pageQuery.offset());
        int window = Math.min(MAX_COMBINED_SCAN, offset + pageQuery.pageSize());
        if (offset >= window) {
            return PageResult.of(List.of(), pageQuery, total);
        }
        List<QueueCandidate> merged = new ArrayList<>();
        if (postTotal > 0) {
            postAiSupport
                    .listAuditQueue(auditStatus, keywordPattern, window, 0)
                    .forEach(row -> merged.add(QueueCandidate.fromPost(row)));
        }
        if (commentTotal > 0) {
            commentAiSupport
                    .listAuditQueue(auditStatus, keywordPattern, window, 0)
                    .forEach(row -> merged.add(QueueCandidate.fromComment(row)));
        }
        merged.sort(Comparator.comparing(QueueCandidate::createdAt)
                .reversed()
                .thenComparing(QueueCandidate::targetId, Comparator.reverseOrder()));
        if (offset >= merged.size()) {
            return PageResult.of(List.of(), pageQuery, total);
        }
        int end = Math.min(offset + pageQuery.pageSize(), merged.size());
        return PageResult.of(enrichQueueItems(merged.subList(offset, end)), pageQuery, total);
    }

    private List<AuditQueueItemResp> enrichQueueItems(List<QueueCandidate> candidates) {
        if (candidates.isEmpty()) {
            return List.of();
        }
        Set<UUID> authorIds = new LinkedHashSet<>();
        Set<UUID> postIds = new LinkedHashSet<>();
        Set<UUID> commentIds = new LinkedHashSet<>();
        Set<UUID> commentParentPostIds = new LinkedHashSet<>();
        for (QueueCandidate item : candidates) {
            authorIds.add(item.authorId());
            if (item.targetType() == AuditTargetType.POST) {
                postIds.add(item.targetId());
            } else {
                commentIds.add(item.targetId());
                commentParentPostIds.add(item.postId());
            }
        }
        Map<UUID, UserSummary> authors = userDirectory.findAllByIds(authorIds);
        Map<UUID, String> parentTitles =
                commentParentPostIds.isEmpty() ? Map.of() : postAiSupport.findTitlesByIds(commentParentPostIds);
        Map<TargetKey, LatestAuditMeta> latestRecords = fetchLatestAuditMeta(postIds, commentIds);

        return candidates.stream()
                .map(item -> {
                    UserSummary author = authors.get(item.authorId());
                    String nickname = author == null ? DELETED_USER_NICKNAME : author.nickname();
                    String title =
                            item.targetType() == AuditTargetType.POST ? item.title() : parentTitles.get(item.postId());
                    LatestAuditMeta meta =
                            latestRecords.get(new TargetKey(item.targetType().name(), item.targetId()));
                    return new AuditQueueItemResp(
                            item.targetType(),
                            item.targetId(),
                            item.postId(),
                            title,
                            item.content(),
                            item.postType(),
                            item.authorId(),
                            nickname,
                            item.contentStatus(),
                            item.auditStatus(),
                            item.visibility(),
                            meta == null ? null : meta.source(),
                            meta == null ? null : meta.reason(),
                            meta == null ? null : meta.createdAt(),
                            item.createdAt());
                })
                .toList();
    }

    private Map<TargetKey, LatestAuditMeta> fetchLatestAuditMeta(Set<UUID> postIds, Set<UUID> commentIds) {
        Map<TargetKey, LatestAuditMeta> map = new HashMap<>();
        loadLatestForType("POST", postIds, map);
        loadLatestForType("COMMENT", commentIds, map);
        return map;
    }

    private void loadLatestForType(String targetType, Set<UUID> targetIds, Map<TargetKey, LatestAuditMeta> out) {
        if (targetIds.isEmpty()) {
            return;
        }
        String sql =
                """
                SELECT DISTINCT ON (target_id) target_id, decision_source, reason, created_at
                  FROM audit_records
                 WHERE target_type = ?
                   AND target_id = ANY(?::uuid[])
                 ORDER BY target_id, created_at DESC, id DESC
                """;
        jdbcTemplate.query(
                sql,
                (PreparedStatement ps) -> {
                    ps.setString(1, targetType);
                    setUuidArray(ps, 2, targetIds);
                },
                (ResultSet rs) -> {
                    UUID id = rs.getObject("target_id", UUID.class);
                    out.put(
                            new TargetKey(targetType, id),
                            new LatestAuditMeta(
                                    rs.getString("decision_source"),
                                    rs.getString("reason"),
                                    readInstant(rs, "created_at")));
                });
    }

    private <T> List<T> query(String sql, List<Object> args, RowMapper<T> rowMapper) {
        return jdbcTemplate.query(
                con -> {
                    PreparedStatement ps = con.prepareStatement(sql);
                    int index = 1;
                    for (Object arg : args) {
                        if (arg instanceof UuidArrayArg arrayArg) {
                            setUuidArray(ps, index, arrayArg.ids());
                        } else {
                            ps.setObject(index, arg);
                        }
                        index++;
                    }
                    return ps;
                },
                rowMapper);
    }

    private static void setUuidArray(PreparedStatement ps, int index, Collection<UUID> ids) throws SQLException {
        Array array = ps.getConnection().createArrayOf("uuid", ids.toArray());
        ps.setArray(index, array);
    }

    private static RecordRow mapRecordRow(ResultSet rs, int rowNum) throws SQLException {
        return new RecordRow(
                rs.getObject("id", UUID.class),
                rs.getString("target_type"),
                rs.getObject("target_id", UUID.class),
                rs.getString("decision_source"),
                rs.getString("action"),
                rs.getString("from_audit_status"),
                rs.getString("to_audit_status"),
                rs.getString("from_content_status"),
                rs.getString("to_content_status"),
                rs.getString("reason"),
                rs.getObject("operator_id", UUID.class),
                rs.getString("model_name"),
                readInstant(rs, "created_at"));
    }

    private static Instant readInstant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static String normalizeAuditStatus(String raw) {
        if (raw == null || raw.isBlank()) {
            return "MANUAL_REVIEW";
        }
        String normalized = raw.strip().toUpperCase(Locale.ROOT);
        if ("ALL".equals(normalized)) {
            return null;
        }
        return switch (normalized) {
            case "PENDING_AI",
                    "AI_PASSED",
                    "MANUAL_REVIEW",
                    "AI_REJECTED",
                    "MANUAL_PASSED",
                    "MANUAL_REJECTED" -> normalized;
            default -> throw new BusinessException(ErrorCode.BAD_REQUEST, "不支持的 auditStatus 筛选值");
        };
    }

    private static String normalizeDecisionSource(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String normalized = raw.strip().toUpperCase(Locale.ROOT);
        return switch (normalized) {
            case "DFA", "AI", "MANUAL", "SYSTEM" -> normalized;
            default -> throw new BusinessException(ErrorCode.BAD_REQUEST, "decisionSource 仅支持 DFA/AI/MANUAL/SYSTEM");
        };
    }

    private static String normalizeDecisionReason(boolean approve, String rawReason) {
        if (rawReason == null || rawReason.isBlank()) {
            return approve ? "管理员人工复审通过" : "管理员人工复审驳回并下架";
        }
        return rawReason.strip();
    }

    private record UuidArrayArg(Set<UUID> ids) {}

    private record TargetKey(String targetType, UUID targetId) {}

    private record LatestAuditMeta(String source, String reason, Instant createdAt) {}

    private record QueueCandidate(
            AuditTargetType targetType,
            UUID targetId,
            UUID postId,
            String title,
            String content,
            String postType,
            UUID authorId,
            String contentStatus,
            String auditStatus,
            String visibility,
            Instant createdAt) {

        static QueueCandidate fromPost(PostAuditQueueRow row) {
            return new QueueCandidate(
                    AuditTargetType.POST,
                    row.postId(),
                    row.postId(),
                    row.title(),
                    row.content() == null ? "" : row.content(),
                    row.postType(),
                    row.authorId(),
                    row.status(),
                    row.auditStatus(),
                    row.visibility(),
                    row.createdAt());
        }

        static QueueCandidate fromComment(CommentAuditQueueRow row) {
            return new QueueCandidate(
                    AuditTargetType.COMMENT,
                    row.commentId(),
                    row.postId(),
                    null,
                    row.content(),
                    null,
                    row.authorId(),
                    row.status(),
                    row.auditStatus(),
                    null,
                    row.createdAt());
        }
    }

    private record RecordRow(
            UUID id,
            String targetType,
            UUID targetId,
            String decisionSource,
            String action,
            String fromAuditStatus,
            String toAuditStatus,
            String fromContentStatus,
            String toContentStatus,
            String reason,
            UUID operatorId,
            String modelName,
            Instant createdAt) {}
}
