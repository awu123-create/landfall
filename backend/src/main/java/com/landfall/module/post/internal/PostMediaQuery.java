package com.landfall.module.post.internal;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/** 作品媒体读取的唯一 SQL 来源：详情聚合与编辑草稿共用，严格按发布/编辑时写入的 sort_order 排序。 */
final class PostMediaQuery {

    private static final String SQL =
            """
            SELECT id, media_type, raw_url, cover_url, hls_url, play_mode,
                   metadata ->> 'width' AS width,
                   metadata ->> 'height' AS height,
                   metadata ->> 'durationSeconds' AS duration_seconds
              FROM media_assets
             WHERE post_id = ?::uuid
             ORDER BY sort_order, created_at, id
            """;

    private PostMediaQuery() {}

    static List<PostMediaResp> findByPost(JdbcTemplate jdbcTemplate, UUID postId) {
        return jdbcTemplate.query(SQL, (rs, rowNum) -> map(rs), postId.toString());
    }

    private static PostMediaResp map(ResultSet rs) throws SQLException {
        return new PostMediaResp(
                rs.getObject("id", UUID.class),
                rs.getString("media_type"),
                rs.getString("raw_url"),
                rs.getString("cover_url"),
                rs.getString("hls_url"),
                rs.getString("play_mode"),
                parseInteger(rs.getString("width")),
                parseInteger(rs.getString("height")),
                parseInteger(rs.getString("duration_seconds")));
    }

    private static Integer parseInteger(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Integer.valueOf(raw);
        } catch (NumberFormatException ex) {
            return null;
        }
    }
}
