package com.landfall.module.interaction;

import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.common.api.PageQuery;
import com.landfall.common.api.PageResult;
import com.landfall.common.api.PaginationProperties;
import com.landfall.common.persistence.SqlPatterns;
import com.landfall.module.auth.UserDirectory;
import com.landfall.module.auth.UserSummary;
import com.landfall.module.post.PostInteractionSupport;
import java.sql.Array;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 管理后台（包 6）的评论治理门面：列表筛选、下架与恢复，替代原跨模块 {@code CommentModerationFacade}。
 *
 * <p>严格执行 {@code PRIVATE} 私密作品隔离：列表按 {@code postId} 精确过滤时私密作品直接返回空页，
 * 全量列表排除全部私密作品；下架与恢复前锁定所属作品并拒绝私密帖。用户自删（{@code DELETED}）
 * 是不可逆终态，禁止后台复活。
 */
@Service
public class CommentModerationService {

    /**
     * 公开评论数唯一计算不变量：根 {@code NORMAL} 且（一级评论或其所属根仍 {@code NORMAL}）才计入，
     * 必须在持有 {@code posts(postId)} 行锁的同一事务内执行后回写 {@code posts.comment_count}。
     */
    public static final String EXACT_PUBLIC_COUNT_SQL =
            """
            SELECT COUNT(*)
              FROM comments c
              LEFT JOIN comments r ON r.id = c.root_id
             WHERE c.post_id = ?::uuid
               AND c.status = 'NORMAL'
               AND (c.root_id IS NULL OR r.status = 'NORMAL')
            """;

    private static final String DELETED_USER_NICKNAME = "已注销用户";

    private static final String SELECT_COLUMNS =
            """
            SELECT c.id, c.post_id, c.user_id, c.content, c.status, c.root_id, c.created_at,
                   c.report_count,
                   (SELECT r.reason FROM comment_reports r
                     WHERE r.comment_id = c.id
                     ORDER BY r.created_at DESC, r.id DESC
                     LIMIT 1) AS latest_report_reason
              FROM comments c
            """;

    private final JdbcTemplate jdbcTemplate;
    private final PostInteractionSupport postInteractionSupport;
    private final UserDirectory userDirectory;
    private final PaginationProperties paginationProperties;

    public CommentModerationService(
            JdbcTemplate jdbcTemplate,
            PostInteractionSupport postInteractionSupport,
            UserDirectory userDirectory,
            PaginationProperties paginationProperties) {
        this.jdbcTemplate = jdbcTemplate;
        this.postInteractionSupport = postInteractionSupport;
        this.userDirectory = userDirectory;
        this.paginationProperties = paginationProperties;
    }

    /** 后台评论分页：含被软删记录；{@code PRIVATE} 私密作品评论彻底隔离；当页作者一次批量回填昵称。 */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PageResult<CommentAdminSummary> page(CommentAdminQuery query) {
        String status = normalizeStatus(query.status());
        String keywordPattern = SqlPatterns.containsIlike(query.keyword());
        PageQuery pageQuery = paginationProperties.resolve(query.page(), query.pageSize());

        // 私密作品隔离（1A）：按 postId 精确过滤时私密作品直接空页。
        if (query.postId() != null && !postInteractionSupport.isNonPrivatePost(query.postId())) {
            return PageResult.of(List.of(), pageQuery, 0L);
        }

        StringBuilder where = new StringBuilder(" WHERE TRUE");
        List<Object> args = new ArrayList<>();
        if (query.postId() != null) {
            where.append(" AND c.post_id = ?::uuid");
            args.add(query.postId().toString());
        } else {
            Set<UUID> privatePostIds = postInteractionSupport.findPrivatePostIds();
            if (!privatePostIds.isEmpty()) {
                where.append(" AND NOT (c.post_id = ANY(?::uuid[]))");
                args.add(new UuidArrayArg(privatePostIds));
            }
        }
        if (status != null) {
            where.append(" AND c.status = ?");
            args.add(status);
        }
        if (keywordPattern != null) {
            where.append(" AND c.content ILIKE ? ESCAPE '\\'");
            args.add(keywordPattern);
        }
        boolean reportedOnly = Boolean.TRUE.equals(query.reportedOnly());
        if (reportedOnly) {
            where.append(" AND c.report_count > 0");
        }

        String countSql = "SELECT COUNT(*) FROM comments c" + where;
        Long counted = query(countSql, args, (rs, rowNum) -> rs.getLong(1)).stream()
                .findFirst()
                .orElse(0L);
        if (counted == 0L) {
            return PageResult.of(List.of(), pageQuery, 0L);
        }

        String orderSql = reportedOnly
                ? " ORDER BY c.report_count DESC, c.created_at DESC, c.id DESC LIMIT ? OFFSET ?"
                : " ORDER BY c.created_at DESC, c.id DESC LIMIT ? OFFSET ?";
        String pageSql = SELECT_COLUMNS + where + orderSql;
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(pageQuery.pageSize());
        pageArgs.add(pageQuery.offset());
        List<AdminRow> rows = query(pageSql, pageArgs, (rs, rowNum) -> mapRow(rs));

        Map<UUID, UserSummary> users = userDirectory.findAllByIds(
                rows.stream().map(AdminRow::userId).distinct().toList());
        List<CommentAdminSummary> items = rows.stream()
                .map(row -> toSummary(row, users.get(row.userId())))
                .toList();
        return PageResult.of(items, pageQuery, counted);
    }

    /** 下架评论：仅 {@code NORMAL} / {@code SHADOW_HIDDEN} 可转 {@code TAKEDOWN}，已是 {@code TAKEDOWN} 幂等成功。 */
    @Transactional(rollbackFor = Exception.class)
    public void takedown(UUID commentId) {
        CommentRow comment = selectComment(commentId);
        if (comment == null || "DELETED".equals(comment.status())) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }
        if (!postInteractionSupport.tryLockNonPrivatePost(comment.postId())) {
            // 所属作品为 PRIVATE 私密帖或不存在：与评论不存在同响应。
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }
        int rows = jdbcTemplate.update(
                "UPDATE comments SET status = 'TAKEDOWN' WHERE id = ?::uuid AND status IN ('NORMAL', 'SHADOW_HIDDEN')",
                commentId.toString());
        if (rows == 0 && !"TAKEDOWN".equals(selectComment(commentId).status())) {
            // 并发被改为 DELETED：重检后按未找到处理。
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }
        postInteractionSupport.setCommentCount(comment.postId(), (int) exactPublicCount(comment.postId()));
    }

    /**
     * 恢复被下架评论：仅 {@code SHADOW_HIDDEN} / {@code TAKEDOWN} 可转回 {@code NORMAL}；
     * 用户自删或删号写入的 {@code DELETED} 是不可逆终态，禁止后台复活。
     */
    @Transactional(rollbackFor = Exception.class)
    public void restore(UUID commentId) {
        CommentRow comment = selectComment(commentId);
        if (comment == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }
        if (!postInteractionSupport.tryLockNonPrivatePost(comment.postId())) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }
        comment = selectComment(commentId);
        if (comment == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }
        if ("DELETED".equals(comment.status())) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "用户已删除的评论不可恢复");
        }
        int rows = jdbcTemplate.update(
                "UPDATE comments SET status = 'NORMAL' WHERE id = ?::uuid AND status IN ('SHADOW_HIDDEN', 'TAKEDOWN')",
                commentId.toString());
        if (rows == 0 && !"NORMAL".equals(selectComment(commentId).status())) {
            // 并发被改为 DELETED 终态。
            throw new BusinessException(ErrorCode.BAD_REQUEST, "用户已删除的评论不可恢复");
        }
        postInteractionSupport.setCommentCount(comment.postId(), (int) exactPublicCount(comment.postId()));
    }

    private CommentRow selectComment(UUID commentId) {
        List<CommentRow> rows = jdbcTemplate.query(
                "SELECT post_id, status FROM comments WHERE id = ?::uuid",
                (rs, rowNum) -> new CommentRow(rs.getObject("post_id", UUID.class), rs.getString("status")),
                commentId.toString());
        return rows.isEmpty() ? null : rows.get(0);
    }

    private long exactPublicCount(UUID postId) {
        Long counted = jdbcTemplate.queryForObject(EXACT_PUBLIC_COUNT_SQL, Long.class, postId.toString());
        return counted == null ? 0L : counted;
    }

    private <T> List<T> query(String sql, List<Object> args, org.springframework.jdbc.core.RowMapper<T> rowMapper) {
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
                Array array =
                        ps.getConnection().createArrayOf("uuid", arrayArg.ids().toArray());
                ps.setArray(index, array);
            } else {
                ps.setObject(index, arg);
            }
            index++;
        }
    }

    private static AdminRow mapRow(java.sql.ResultSet rs) throws SQLException {
        OffsetDateTime createdAt = rs.getObject("created_at", OffsetDateTime.class);
        return new AdminRow(
                rs.getObject("id", UUID.class),
                rs.getObject("post_id", UUID.class),
                rs.getObject("user_id", UUID.class),
                rs.getString("content"),
                rs.getString("status"),
                rs.getObject("root_id", UUID.class),
                rs.getInt("report_count"),
                rs.getString("latest_report_reason"),
                createdAt == null ? null : createdAt.toInstant());
    }

    private static CommentAdminSummary toSummary(AdminRow row, UserSummary author) {
        String nickname = author == null ? DELETED_USER_NICKNAME : author.nickname();
        return new CommentAdminSummary(
                row.commentId(),
                row.postId(),
                row.userId(),
                nickname,
                row.content(),
                row.status(),
                row.rootId(),
                row.reportCount(),
                row.latestReportReason(),
                row.createdAt());
    }

    private static String normalizeStatus(String status) {
        if (status == null || status.isBlank()) {
            return null;
        }
        String normalized = status.strip().toUpperCase(Locale.ROOT);
        return switch (normalized) {
            case "NORMAL", "SHADOW_HIDDEN", "TAKEDOWN", "DELETED" -> normalized;
            default -> throw new BusinessException(
                    ErrorCode.BAD_REQUEST, "status 仅支持 NORMAL/SHADOW_HIDDEN/TAKEDOWN/DELETED");
        };
    }

    /** 作为 SQL 参数传入的 {@code uuid[]} 集合标记，绑定阶段转为真实数组参数。 */
    private record UuidArrayArg(Set<UUID> ids) {}

    private record CommentRow(UUID postId, String status) {}

    private record AdminRow(
            UUID commentId,
            UUID postId,
            UUID userId,
            String content,
            String status,
            UUID rootId,
            int reportCount,
            String latestReportReason,
            java.time.Instant createdAt) {}
}
