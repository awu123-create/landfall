package com.landfall.module.post.internal.query;

import com.landfall.module.auth.UserDirectory;
import com.landfall.module.auth.UserSummary;
import com.landfall.module.post.PostStatMetrics;
import com.landfall.module.post.TagPostCount;
import com.landfall.module.post.TopRatedPostMetric;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 作品模块向统计模块暴露的跨模块只读指标 Bean 配置。
 */
@Configuration
class PostStatConfig {

    private static final String FALLBACK_AUTHOR_NICKNAME = "已注销用户";

    private static final String COUNT_PUBLISHED_SQL =
            "SELECT COUNT(*) FROM posts WHERE status = 'PUBLISHED' AND visibility = 'PUBLIC'";

    private static final String TOP_TAGS_SQL =
            """
            SELECT t.id, t.name, COUNT(DISTINCT pt.post_id) AS post_count
              FROM post_tags pt
              JOIN tags t ON t.id = pt.tag_id
              JOIN posts p ON p.id = pt.post_id
             WHERE p.status = 'PUBLISHED' AND p.visibility = 'PUBLIC'
             GROUP BY t.id, t.name
             ORDER BY post_count DESC, t.name ASC
             LIMIT ?
            """;

    private static final String CONTENT_TYPE_DISTRIBUTION_SQL =
            """
            SELECT post_type, COUNT(*) AS post_count
              FROM posts
             WHERE status = 'PUBLISHED' AND visibility = 'PUBLIC'
             GROUP BY post_type
            """;

    private static final String TOP_RATED_POSTS_SQL =
            """
            SELECT id, author_id, title, post_type, rating_avg, rating_count, like_count
              FROM posts
             WHERE status = 'PUBLISHED' AND visibility = 'PUBLIC' AND rating_count > 0
             ORDER BY rating_avg DESC, rating_count DESC, like_count DESC, created_at DESC, id DESC
             LIMIT ?
            """;

    private static final String DAILY_PUBLISHED_POSTS_SQL =
            """
            SELECT (created_at AT TIME ZONE ?)::date AS stat_date, COUNT(*) AS post_count
              FROM posts
             WHERE status = 'PUBLISHED' AND visibility = 'PUBLIC'
               AND created_at >= ?
               AND created_at < ?
             GROUP BY stat_date
             ORDER BY stat_date
            """;

    @Bean
    PostStatMetrics postStatMetrics(JdbcTemplate jdbcTemplate, UserDirectory userDirectory) {
        return new PostStatMetrics(
                () -> countPublishedPosts(jdbcTemplate),
                limit -> queryTopTags(jdbcTemplate, limit),
                () -> queryContentTypeDistribution(jdbcTemplate),
                limit -> queryTopRatedPosts(jdbcTemplate, userDirectory, limit),
                (fromInclusive, toExclusive, zone) ->
                        queryDailyPublishedPosts(jdbcTemplate, fromInclusive, toExclusive, zone));
    }

    private static Map<LocalDate, Long> queryDailyPublishedPosts(
            JdbcTemplate jdbcTemplate, Instant fromInclusive, Instant toExclusive, ZoneId zone) {
        Map<LocalDate, Long> daily = new HashMap<>();
        jdbcTemplate.query(
                DAILY_PUBLISHED_POSTS_SQL,
                rs -> {
                    daily.put(rs.getObject("stat_date", LocalDate.class), rs.getLong("post_count"));
                },
                zone.getId(),
                fromInclusive.atOffset(ZoneOffset.UTC),
                toExclusive.atOffset(ZoneOffset.UTC));
        return daily;
    }

    private static long countPublishedPosts(JdbcTemplate jdbcTemplate) {
        Long count = jdbcTemplate.queryForObject(COUNT_PUBLISHED_SQL, Long.class);
        return count == null ? 0L : count;
    }

    private static List<TagPostCount> queryTopTags(JdbcTemplate jdbcTemplate, int limit) {
        return jdbcTemplate.query(
                TOP_TAGS_SQL,
                (rs, rowNum) -> new TagPostCount(
                        rs.getObject("id", UUID.class), rs.getString("name"), rs.getLong("post_count")),
                limit);
    }

    private static Map<String, Long> queryContentTypeDistribution(JdbcTemplate jdbcTemplate) {
        Map<String, Long> distribution = new HashMap<>();
        jdbcTemplate.query(CONTENT_TYPE_DISTRIBUTION_SQL, rs -> {
            distribution.put(rs.getString("post_type"), rs.getLong("post_count"));
        });
        return distribution;
    }

    private static List<TopRatedPostMetric> queryTopRatedPosts(
            JdbcTemplate jdbcTemplate, UserDirectory userDirectory, int limit) {
        List<RatedPostRow> rows = jdbcTemplate.query(
                TOP_RATED_POSTS_SQL,
                (rs, rowNum) -> new RatedPostRow(
                        rs.getObject("id", UUID.class),
                        rs.getObject("author_id", UUID.class),
                        rs.getString("title"),
                        rs.getString("post_type"),
                        rs.getBigDecimal("rating_avg"),
                        rs.getInt("rating_count"),
                        rs.getInt("like_count")),
                limit);
        if (rows.isEmpty()) {
            return List.of();
        }

        Set<UUID> authorIds = new LinkedHashSet<>();
        for (RatedPostRow row : rows) {
            authorIds.add(row.authorId());
        }
        Map<UUID, UserSummary> authors = userDirectory.findAllByIds(authorIds);
        return rows.stream()
                .map(row -> {
                    UserSummary author = authors.get(row.authorId());
                    String nickname = author != null
                                    && author.nickname() != null
                                    && !author.nickname().isBlank()
                            ? author.nickname()
                            : FALLBACK_AUTHOR_NICKNAME;
                    return new TopRatedPostMetric(
                            row.postId(),
                            row.title(),
                            nickname,
                            row.contentType(),
                            row.ratingAvg(),
                            row.ratingCount(),
                            row.likeCount());
                })
                .toList();
    }

    private record RatedPostRow(
            UUID postId,
            UUID authorId,
            String title,
            String contentType,
            BigDecimal ratingAvg,
            int ratingCount,
            int likeCount) {}
}
