package com.landfall.module.post;

import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.common.api.PageQuery;
import com.landfall.common.api.PageResult;
import com.landfall.common.api.PaginationProperties;
import com.landfall.common.persistence.SqlPatterns;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 管理后台（包 6）的标签治理门面：按关键词分页与删除（不提供篡改用户原帖表达的后台标签重命名）。
 *
 * <p>严格执行 {@code PRIVATE} 私密作品隔离：{@code post_count} 仅统计未删除且非私密的关联作品，
 * 仅被私密作品使用而无任何非私密活跃关联的私人标签不在后台标签列表暴露。
 */
@Service
public class TagModerationService {

    private static final String NON_PRIVATE_ACTIVE_COUNT_SQL =
            """
            (SELECT COUNT(*)
               FROM post_tags pt
               JOIN posts p ON p.id = pt.post_id
              WHERE pt.tag_id = t.id
                AND p.status <> 'DELETED'
                AND p.visibility <> 'PRIVATE')
            """;

    private static final String EXCLUDE_PURE_PRIVATE_TAG_PREDICATE =
            """
            NOT (
                EXISTS (
                    SELECT 1
                      FROM post_tags pt_priv
                      JOIN posts p_priv ON p_priv.id = pt_priv.post_id
                     WHERE pt_priv.tag_id = t.id
                       AND p_priv.visibility = 'PRIVATE'
                )
                AND NOT EXISTS (
                    SELECT 1
                      FROM post_tags pt_pub
                      JOIN posts p_pub ON p_pub.id = pt_pub.post_id
                     WHERE pt_pub.tag_id = t.id
                       AND p_pub.status <> 'DELETED'
                       AND p_pub.visibility <> 'PRIVATE'
                )
            )
            """;

    private static final String SELECT_COLUMNS =
            "SELECT t.id, t.name, t.created_at, " + NON_PRIVATE_ACTIVE_COUNT_SQL + " AS post_count FROM tags t";

    private static final RowMapper<TagSummary> ROW_MAPPER = (rs, rowNum) -> new TagSummary(
            rs.getObject("id", UUID.class),
            rs.getString("name"),
            rs.getLong("post_count"),
            readInstant(rs, "created_at"));

    private final JdbcTemplate jdbcTemplate;
    private final PaginationProperties paginationProperties;

    public TagModerationService(JdbcTemplate jdbcTemplate, PaginationProperties paginationProperties) {
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate must not be null");
        this.paginationProperties =
                Objects.requireNonNull(paginationProperties, "paginationProperties must not be null");
    }

    @Transactional(readOnly = true)
    public PageResult<TagSummary> search(TagAdminQuery query) {
        String keywordPattern = SqlPatterns.containsIlike(query.keyword());
        PageQuery pageQuery = paginationProperties.resolve(query.page(), query.pageSize());

        StringBuilder where = new StringBuilder(" WHERE ").append(EXCLUDE_PURE_PRIVATE_TAG_PREDICATE);
        List<Object> params = new ArrayList<>();
        if (keywordPattern != null) {
            where.append(" AND t.name ILIKE ? ESCAPE '\\'");
            params.add(keywordPattern);
        }

        Long total = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM tags t" + where, Long.class, params.toArray());
        long totalCount = total == null ? 0L : total;
        if (totalCount == 0L) {
            return PageResult.of(List.of(), pageQuery, 0L);
        }

        List<Object> pageParams = new ArrayList<>(params);
        pageParams.add(pageQuery.pageSize());
        pageParams.add(pageQuery.offset());
        List<TagSummary> items = jdbcTemplate.query(
                SELECT_COLUMNS + where + " ORDER BY post_count DESC, t.name ASC LIMIT ? OFFSET ?",
                ROW_MAPPER,
                pageParams.toArray());
        return PageResult.of(items, pageQuery, totalCount);
    }

    @Transactional(rollbackFor = Exception.class)
    public void delete(UUID tagId) {
        Objects.requireNonNull(tagId, "tagId must not be null");
        int rows = jdbcTemplate.update(
                "DELETE FROM tags t WHERE t.id = ?::uuid AND " + EXCLUDE_PURE_PRIVATE_TAG_PREDICATE, tagId.toString());
        if (rows == 0) {
            throw new BusinessException(ErrorCode.TAG_NOT_FOUND);
        }
    }

    private static Instant readInstant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
