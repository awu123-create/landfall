package com.landfall.module.post.internal;

import com.landfall.module.media.BoundPostPlayabilityLookup;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 向媒体模块提供作品可播放状态查询实现：仅当作品物理存在且处于 {@code PUBLISHED} 状态时允许继续下发或渲染 HLS 播放列表。
 */
@Configuration
class PostMediaPlayabilityConfig {

    @Bean
    BoundPostPlayabilityLookup boundPostPlayabilityLookup(JdbcTemplate jdbcTemplate) {
        return postId -> {
            if (postId == null) {
                return false;
            }
            List<Integer> rows = jdbcTemplate.query(
                    "SELECT 1 FROM posts WHERE id = ?::uuid AND status = 'PUBLISHED'",
                    (rs, rowNum) -> 1,
                    postId.toString());
            return !rows.isEmpty();
        };
    }
}
