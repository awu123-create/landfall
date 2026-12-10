package com.landfall.module.post;

import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.common.api.PageQuery;
import com.landfall.common.api.PageResult;
import com.landfall.common.api.PaginationProperties;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;

/**
 * 管理后台（包 6）的标签治理门面：按关键词分页、改名与删除。
 *
 * <p>标签名在写入前统一归一化（去首尾空白、去前导 #、转小写），与发帖时的归一化口径一致；
 * 重名由 {@code uk_tags_name} 唯一索引兜底并翻译为 {@code 30204}。删除标签会通过
 * {@code post_tags} 的级联外键解除关联，作品本身不受影响。
 */
@Service
public class TagModerationService {

    private static final int MAX_TAG_NAME_LENGTH = 50;
    private static final String SELECT_COLUMNS =
            """
            SELECT t.id, t.name, t.created_at,
                   (SELECT COUNT(*) FROM post_tags pt WHERE pt.tag_id = t.id) AS post_count
            FROM tags t
            """;
    private static final RowMapper<TagSummary> ROW_MAPPER = (rs, rowNum) -> new TagSummary(
            rs.getObject("id", UUID.class),
            rs.getString("name"),
            rs.getLong("post_count"),
            readInstant(rs, "created_at"));

    private final JdbcTemplate jdbcTemplate;
    private final PaginationProperties paginationProperties;

    public TagModerationService(JdbcTemplate jdbcTemplate, PaginationProperties paginationProperties) {
        this.jdbcTemplate = jdbcTemplate;
        this.paginationProperties = paginationProperties;
    }

    public PageResult<TagSummary> search(TagAdminQuery query) {
        String keyword = query.keyword() == null ? null : query.keyword().strip();
        boolean hasKeyword = keyword != null && !keyword.isEmpty();

        PageQuery pageQuery = paginationProperties.resolve(query.page(), query.pageSize());
        String where = hasKeyword ? " WHERE position(lower(?) in lower(t.name)) > 0" : "";
        List<Object> params = new ArrayList<>();
        if (hasKeyword) {
            params.add(keyword);
        }

        Long total = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM tags t" + where, Long.class, params.toArray());
        long totalCount = total == null ? 0L : total;
        if (totalCount == 0) {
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

    public void rename(UUID tagId, String newName) {
        String normalized = normalize(newName);
        try {
            int rows = jdbcTemplate.update("UPDATE tags SET name = ? WHERE id = ?::uuid", normalized, tagId.toString());
            if (rows == 0) {
                throw new BusinessException(ErrorCode.TAG_NOT_FOUND);
            }
        } catch (DuplicateKeyException ex) {
            throw new BusinessException(ErrorCode.TAG_NAME_DUPLICATED);
        }
    }

    public void delete(UUID tagId) {
        int rows = jdbcTemplate.update("DELETE FROM tags WHERE id = ?::uuid", tagId.toString());
        if (rows == 0) {
            throw new BusinessException(ErrorCode.TAG_NOT_FOUND);
        }
    }

    private static String normalize(String name) {
        if (name == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "标签名不能为空");
        }
        String normalized = name.strip().replaceFirst("^#+", "").strip().toLowerCase(Locale.ROOT);
        if (normalized.isEmpty()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "标签名不能为空");
        }
        if (normalized.length() > MAX_TAG_NAME_LENGTH) {
            throw new BusinessException(ErrorCode.TAG_TOO_LONG);
        }
        return normalized;
    }

    private static Instant readInstant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
