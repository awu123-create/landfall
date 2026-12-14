package com.landfall.module.post;

import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.common.api.PageQuery;
import com.landfall.common.api.PageResult;
import com.landfall.common.api.PaginationProperties;
import com.landfall.common.persistence.SqlPatterns;
import com.landfall.module.auth.UserDirectory;
import com.landfall.module.auth.UserSummary;
import com.landfall.module.media.MediaAssetBinder;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 管理后台（包 6）的作品治理门面：列表筛选、下架、恢复与逻辑删除。
 *
 * <p>严格执行 {@code PRIVATE} 私密作品隔离：后台列表、下架、恢复与删除均不可见或触碰 {@code visibility = 'PRIVATE'} 的作品；
 * 下架与恢复只改 {@code status}，绝不覆盖 {@code visibility}；逻辑删除进入终态后同步解绑媒体素材以供孤儿任务回收对象存储文件。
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
    private final MediaAssetBinder mediaAssetBinder;

    public PostModerationService(
            JdbcTemplate jdbcTemplate,
            PaginationProperties paginationProperties,
            UserDirectory userDirectory,
            MediaAssetBinder mediaAssetBinder) {
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate must not be null");
        this.paginationProperties =
                Objects.requireNonNull(paginationProperties, "paginationProperties must not be null");
        this.userDirectory = Objects.requireNonNull(userDirectory, "userDirectory must not be null");
        this.mediaAssetBinder = Objects.requireNonNull(mediaAssetBinder, "mediaAssetBinder must not be null");
    }

    @Transactional(readOnly = true)
    public PageResult<PostAdminSummary> search(PostAdminQuery query) {
        String status = normalizeStatus(query.status());
        String postType = normalizePostType(query.postType());
        String keywordPattern = SqlPatterns.containsIlike(query.keyword());

        PageQuery pageQuery = paginationProperties.resolve(query.page(), query.pageSize());
        List<Object> params = new ArrayList<>();
        String where = buildWhere(query.authorId(), status, postType, keywordPattern, params);

        Long total = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM posts p" + where, Long.class, params.toArray());
        long totalCount = total == null ? 0L : total;
        if (totalCount == 0L) {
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

    /** 下架违规作品：仅非私密且处于 PUBLISHED 的作品可下架，保留原可见性。 */
    @Transactional(rollbackFor = Exception.class)
    public void takedown(UUID postId) {
        transition(postId, "TAKEDOWN", "MANUAL_REJECTED", "PUBLISHED");
    }

    /** 恢复被下架作品：仅非私密且处于 TAKEDOWN 的作品可恢复。 */
    @Transactional(rollbackFor = Exception.class)
    public void restore(UUID postId) {
        transition(postId, "PUBLISHED", "MANUAL_PASSED", "TAKEDOWN");
    }

    /** 后台逻辑删除非私密作品：置 DELETED 并解绑关联媒体；已删除或私密作品统一返回 30001。 */
    @Transactional(rollbackFor = Exception.class)
    public void softDelete(UUID postId) {
        Objects.requireNonNull(postId, "postId must not be null");
        List<UUID> locked = jdbcTemplate.query(
                """
                SELECT id
                  FROM posts
                 WHERE id = ?::uuid
                   AND visibility <> 'PRIVATE'
                   AND status <> 'DELETED'
                 FOR NO KEY UPDATE
                """,
                (rs, rowNum) -> rs.getObject("id", UUID.class),
                postId.toString());
        if (locked.isEmpty()) {
            throw new BusinessException(ErrorCode.POST_NOT_FOUND);
        }
        jdbcTemplate.update(
                "UPDATE posts SET status = 'DELETED', updated_at = now() WHERE id = ?::uuid", postId.toString());
        mediaAssetBinder.unbindAll(postId);
    }

    /** 查询指定作者当前全部未删除作品 ID（供用户软删级联统一按 UUID 升序合并加锁）。 */
    @Transactional(propagation = Propagation.MANDATORY, rollbackFor = Exception.class)
    public List<UUID> findActivePostIdsByAuthor(UUID authorId) {
        Objects.requireNonNull(authorId, "authorId must not be null");
        return jdbcTemplate.query(
                "SELECT id FROM posts WHERE author_id = ?::uuid AND status <> 'DELETED'",
                (rs, rowNum) -> rs.getObject("id", UUID.class),
                authorId.toString());
    }

    /** 用户软删级联：按作品 UUID 升序锁行，将该作者全部未删作品置为 DELETED 并解绑媒体。 */
    @Transactional(propagation = Propagation.MANDATORY, rollbackFor = Exception.class)
    public void softDeleteAllByAuthor(UUID authorId) {
        Objects.requireNonNull(authorId, "authorId must not be null");
        List<UUID> postIds = jdbcTemplate.query(
                """
                SELECT id
                  FROM posts
                 WHERE author_id = ?::uuid
                   AND status <> 'DELETED'
                 ORDER BY id
                 FOR NO KEY UPDATE
                """,
                (rs, rowNum) -> rs.getObject("id", UUID.class),
                authorId.toString());
        if (postIds.isEmpty()) {
            return;
        }
        jdbcTemplate.update(
                "UPDATE posts SET status = 'DELETED', updated_at = now() WHERE author_id = ?::uuid AND status <> 'DELETED'",
                authorId.toString());
        for (UUID postId : postIds) {
            mediaAssetBinder.unbindAll(postId);
        }
    }

    private void transition(UUID postId, String targetStatus, String targetAuditStatus, String requiredStatus) {
        Objects.requireNonNull(postId, "postId must not be null");
        int rows = jdbcTemplate.update(
                """
                UPDATE posts
                   SET status = ?, audit_status = ?, updated_at = now()
                 WHERE id = ?::uuid
                   AND visibility <> 'PRIVATE'
                   AND status = ?
                """,
                targetStatus,
                targetAuditStatus,
                postId.toString(),
                requiredStatus);
        if (rows == 0) {
            throw new BusinessException(ErrorCode.POST_NOT_FOUND);
        }
    }

    private static String buildWhere(
            UUID authorId, String status, String postType, String keywordPattern, List<Object> params) {
        StringBuilder where = new StringBuilder(" WHERE p.visibility <> 'PRIVATE'");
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
        if (keywordPattern != null) {
            where.append(" AND (p.title ILIKE ? ESCAPE '\\' OR COALESCE(p.content, '') ILIKE ? ESCAPE '\\')");
            params.add(keywordPattern);
            params.add(keywordPattern);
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

    private static Instant readInstant(ResultSet rs, String column) throws SQLException {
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
            Instant createdAt) {}
}
