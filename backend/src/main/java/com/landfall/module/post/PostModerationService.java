package com.landfall.module.post;

import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.common.api.PageQuery;
import com.landfall.common.api.PageResult;
import com.landfall.common.api.PaginationProperties;
import com.landfall.module.auth.UserDirectory;
import com.landfall.module.auth.UserSummary;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;

/**
 * 管理后台（包 6）的作品治理门面：列表筛选、下架、恢复与逻辑删除。
 *
 * <p>门面只做业务动作，不含 HTTP 与鉴权；后台 Controller 由 {@code module.admin} 包一层并校验
 * {@code admin:access} 与细粒度权限。**下架与恢复只改 {@code status}，绝不触碰 {@code visibility}**，
 * 与 {@link PostAccessPolicy} 的可见性口径保持一致。
 */
@Service
public class PostModerationService {

    private static final String SELECT_COLUMNS =
            "SELECT p.id, p.title, p.post_type, p.status, p.visibility, p.author_id, p.created_at FROM posts p";
    private static final String ORDER_AND_PAGE = " ORDER BY p.created_at DESC, p.id DESC LIMIT ? OFFSET ?";
    private static final RowMapper<PostRow> ROW_MAPPER = (rs, rowNum) -> new PostRow(
            rs.getObject("id", UUID.class),
            rs.getString("title"),
            rs.getString("post_type"),
            rs.getString("status"),
            rs.getString("visibility"),
            rs.getObject("author_id", UUID.class),
            readInstant(rs, "created_at"));

    private final JdbcTemplate jdbcTemplate;
    private final PaginationProperties paginationProperties;
    private final UserDirectory userDirectory;

    public PostModerationService(
            JdbcTemplate jdbcTemplate, PaginationProperties paginationProperties, UserDirectory userDirectory) {
        this.jdbcTemplate = jdbcTemplate;
        this.paginationProperties = paginationProperties;
        this.userDirectory = userDirectory;
    }

    public PageResult<PostAdminSummary> search(PostAdminQuery query) {
        String status = normalizeStatus(query.status());
        String postType = normalizePostType(query.postType());
        String keyword = normalizeKeyword(query.keyword());

        PageQuery pageQuery = paginationProperties.resolve(query.page(), query.pageSize());
        List<Object> params = new ArrayList<>();
        String where = buildWhere(query.authorId(), status, postType, keyword, params);

        Long total = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM posts p" + where, Long.class, params.toArray());
        long totalCount = total == null ? 0L : total;
        if (totalCount == 0) {
            return PageResult.of(List.of(), pageQuery, 0L);
        }

        List<Object> pageParams = new ArrayList<>(params);
        pageParams.add(pageQuery.pageSize());
        pageParams.add(pageQuery.offset());
        List<PostRow> rows =
                jdbcTemplate.query(SELECT_COLUMNS + where + ORDER_AND_PAGE, ROW_MAPPER, pageParams.toArray());

        Map<UUID, UserSummary> authors = userDirectory.findAllByIds(
                rows.stream().map(PostRow::authorId).distinct().toList());
        List<PostAdminSummary> items = rows.stream()
                .map(row -> toSummary(row, authors.get(row.authorId())))
                .toList();
        return PageResult.of(items, pageQuery, totalCount);
    }

    /** 下架违规作品：仅 PUBLISHED 可下架，保留原可见性。 */
    public void takedown(UUID postId) {
        transition(postId, "TAKEDOWN", "PUBLISHED");
    }

    /** 恢复被下架作品：仅 TAKEDOWN 可恢复。 */
    public void restore(UUID postId) {
        transition(postId, "PUBLISHED", "TAKEDOWN");
    }

    /** 逻辑删除：幂等，已删除作品再次调用视为不存在。 */
    public void softDelete(UUID postId) {
        int rows = jdbcTemplate.update(
                "UPDATE posts SET status = 'DELETED', updated_at = now() WHERE id = ?::uuid AND status <> 'DELETED'",
                postId.toString());
        if (rows == 0) {
            throw new BusinessException(ErrorCode.POST_NOT_FOUND);
        }
    }

    private void transition(UUID postId, String targetStatus, String requiredStatus) {
        int rows = jdbcTemplate.update(
                "UPDATE posts SET status = ?, updated_at = now() WHERE id = ?::uuid AND status = ?",
                targetStatus,
                postId.toString(),
                requiredStatus);
        if (rows == 0) {
            throw new BusinessException(ErrorCode.POST_NOT_FOUND);
        }
    }

    private static String buildWhere(
            UUID authorId, String status, String postType, String keyword, List<Object> params) {
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        if (status != null) {
            where.append(" AND p.status = ?");
            params.add(status);
        }
        if (postType != null) {
            where.append(" AND p.post_type = ?");
            params.add(postType);
        }
        if (authorId != null) {
            where.append(" AND p.author_id = ?::uuid");
            params.add(authorId.toString());
        }
        if (keyword != null) {
            // 用 position 做包含匹配，避免 LIKE 通配符需要额外转义
            where.append(" AND (position(lower(?) in lower(p.title)) > 0"
                    + " OR position(lower(?) in lower(coalesce(p.content, ''))) > 0)");
            params.add(keyword);
            params.add(keyword);
        }
        return where.toString();
    }

    private static PostAdminSummary toSummary(PostRow row, UserSummary author) {
        String nickname = author == null ? "已注销用户" : author.nickname();
        return new PostAdminSummary(
                row.postId(),
                row.title(),
                row.postType(),
                row.status(),
                row.visibility(),
                row.authorId(),
                nickname,
                row.createdAt());
    }

    private static String normalizeStatus(String status) {
        if (status == null || status.isBlank()) {
            return null;
        }
        String normalized = status.strip().toUpperCase(Locale.ROOT);
        return switch (normalized) {
            case "PUBLISHED", "TAKEDOWN", "DELETED" -> normalized;
            default -> throw new BusinessException(ErrorCode.BAD_REQUEST, "status 仅支持 PUBLISHED/TAKEDOWN/DELETED");
        };
    }

    private static String normalizePostType(String postType) {
        if (postType == null || postType.isBlank()) {
            return null;
        }
        String normalized = postType.strip().toUpperCase(Locale.ROOT);
        return switch (normalized) {
            case "TEXT", "IMAGE", "VIDEO" -> normalized;
            default -> throw new BusinessException(ErrorCode.BAD_REQUEST, "postType 仅支持 TEXT/IMAGE/VIDEO");
        };
    }

    private static String normalizeKeyword(String keyword) {
        if (keyword == null) {
            return null;
        }
        String stripped = keyword.strip();
        return stripped.isEmpty() ? null : stripped;
    }

    private static java.time.Instant readInstant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private record PostRow(
            UUID postId,
            String title,
            String postType,
            String status,
            String visibility,
            UUID authorId,
            java.time.Instant createdAt) {}
}
