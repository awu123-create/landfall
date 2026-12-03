package com.landfall.module.post.internal;

import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.common.api.PageQuery;
import com.landfall.common.api.PageResult;
import com.landfall.module.post.PostAccessPolicy;
import java.math.BigDecimal;
import java.sql.Array;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 包 3 的作品只读查询。
 *
 * <p>可见性口径与 {@link PostAccessPolicy#canView} 保持一致：本类只负责把它翻译成 SQL 谓词，
 * 判定语义仍以策略类为准，两者由 {@code PostQueryVisibilityParityIT} 对拍防漂移。
 *
 * <p>本周的可见性边界（安全默认）：公开流只出 {@code PUBLIC} 与作者本人的作品；
 * 他人的 {@code FRIENDS} 作品一律不出现在公开列表与详情。互关查询门面（#56）就绪后放开。
 */
@Service
public class PostQueryService {

    /**
     * 公开可见性谓词。
     *
     * <p>{@code ?::uuid} 为当前访问者；游客传 {@code null}，此时 {@code p.author_id = NULL} 恒为假，
     * 等价于「只看 PUBLIC」。FRIENDS 分支待互关门面就绪后在此追加。
     */
    private static final String VISIBILITY_PREDICATE = "(p.visibility = 'PUBLIC' OR p.author_id = ?::uuid)";

    private static final String TOP_RATED_MIN_RATINGS = "p.rating_count >= 3";

    private static final String FEED_SQL_TEMPLATE =
            """
            SELECT p.id, p.author_id, p.title, p.post_type, p.created_at,
                   p.like_count, p.collect_count, p.comment_count, p.rating_count, p.rating_avg,
                   u.nickname, u.avatar_url,
                   media.cover_url, media.thumb_url, media.raw_url
              FROM posts p
              JOIN sys_user u ON u.id = p.author_id
              LEFT JOIN LATERAL (
                   SELECT m.cover_url, m.thumb_url, m.raw_url
                     FROM media_assets m
                    WHERE m.post_id = p.id
                    ORDER BY m.created_at, m.id
                    LIMIT 1
              ) media ON TRUE
             WHERE %s
             ORDER BY %s
             LIMIT ? OFFSET ?
            """;

    private static final String COUNT_SQL_TEMPLATE = "SELECT count(*) FROM posts p WHERE %s";

    private static final String DETAIL_SQL =
            """
            SELECT p.id, p.title, p.content, p.post_type, p.visibility, p.status,
                   p.created_at, p.like_count, p.collect_count, p.comment_count,
                   p.rating_count, p.rating_avg, p.author_id,
                   u.nickname, u.avatar_url
              FROM posts p
              JOIN sys_user u ON u.id = p.author_id
             WHERE p.id = ?::uuid
            """;

    private static final String POST_TAGS_SQL =
            """
            SELECT pt.post_id, t.id, t.name
              FROM post_tags pt
              JOIN tags t ON t.id = pt.tag_id
             WHERE pt.post_id = ANY(?::uuid[])
             ORDER BY t.name
            """;

    private static final String MEDIA_SQL =
            """
            SELECT id, media_type, raw_url, cover_url, hls_url, play_mode,
                   metadata ->> 'width' AS width,
                   metadata ->> 'height' AS height,
                   metadata ->> 'durationSeconds' AS duration_seconds
              FROM media_assets
             WHERE post_id = ?::uuid
             ORDER BY created_at, id
            """;

    private final JdbcTemplate jdbcTemplate;
    private final PostAccessPolicy postAccessPolicy;

    PostQueryService(JdbcTemplate jdbcTemplate, PostAccessPolicy postAccessPolicy) {
        this.jdbcTemplate = jdbcTemplate;
        this.postAccessPolicy = postAccessPolicy;
    }

    /** 发现流分页。 */
    @Transactional(readOnly = true)
    public PageResult<PostSummaryResp> listFeed(UUID viewerId, PageQuery pageQuery, PostSort sort) {
        String viewer = viewerId == null ? null : viewerId.toString();
        String where = "p.status = 'PUBLISHED' AND " + VISIBILITY_PREDICATE;

        long total;
        if (sort == PostSort.TOP_RATED) {
            // 契约：默认要求评分人数 >= 3；全站无满足者时降级放宽，而不是返回空列表。
            String ratedWhere = where + " AND " + TOP_RATED_MIN_RATINGS;
            total = count(ratedWhere, viewer);
            if (total == 0) {
                total = count(where, viewer);
            } else {
                where = ratedWhere;
            }
        } else {
            total = count(where, viewer);
        }

        if (total == 0) {
            return PageResult.of(List.of(), pageQuery, 0);
        }

        String sql = FEED_SQL_TEMPLATE.formatted(where, sort.orderByClause());
        List<FeedRow> rows = jdbcTemplate.query(
                sql, (rs, rowNum) -> mapFeedRow(rs), viewer, pageQuery.pageSize(), pageQuery.offset());

        Map<UUID, List<PostTagResp>> tagsByPost =
                loadTags(rows.stream().map(FeedRow::postId).toList());
        List<PostSummaryResp> items = rows.stream()
                .map(row -> row.toSummary(tagsByPost.getOrDefault(row.postId(), List.of())))
                .toList();

        return PageResult.of(items, pageQuery, total);
    }

    /** 详情聚合；无权查看与不存在返回同一错误码，防存在性探测。 */
    @Transactional(readOnly = true)
    public PostDetailResp getDetail(UUID viewerId, UUID postId) {
        List<DetailRow> rows = jdbcTemplate.query(DETAIL_SQL, (rs, rowNum) -> mapDetailRow(rs), postId.toString());
        if (rows.isEmpty()) {
            throw new BusinessException(ErrorCode.POST_NOT_FOUND);
        }

        DetailRow row = rows.get(0);
        // 本周无互关数据源，FRIENDS 一律按不可见处理（安全默认可少显示，不能误泄露）。
        boolean canView = postAccessPolicy.canView(
                viewerId == null ? null : viewerId.toString(),
                row.authorId().toString(),
                row.status(),
                row.visibility(),
                false);
        if (!canView) {
            throw new BusinessException(ErrorCode.POST_NOT_FOUND);
        }

        List<PostTagResp> tags = loadTags(List.of(row.postId())).getOrDefault(row.postId(), List.of());
        List<PostMediaResp> media = jdbcTemplate.query(MEDIA_SQL, (rs, rowNum) -> mapMedia(rs), postId.toString());

        return new PostDetailResp(
                row.postId(),
                row.title(),
                row.content(),
                resolveCover(
                        row.postType(),
                        null,
                        null,
                        media.isEmpty() ? null : media.get(0).coverUrl()),
                row.postType(),
                row.author(),
                tags,
                media,
                row.stats(),
                new PostRatingResp(row.ratingAvg(), row.ratingCount()),
                row.createdAt(),
                null);
    }

    private long count(String where, String viewer) {
        Long counted = jdbcTemplate.queryForObject(COUNT_SQL_TEMPLATE.formatted(where), Long.class, viewer);
        return counted == null ? 0L : counted;
    }

    private Map<UUID, List<PostTagResp>> loadTags(List<UUID> postIds) {
        Map<UUID, List<PostTagResp>> result = new HashMap<>();
        if (postIds.isEmpty()) {
            return result;
        }
        Set<UUID> unique = new LinkedHashSet<>(postIds);
        jdbcTemplate.query(
                POST_TAGS_SQL,
                (PreparedStatement ps) -> {
                    Array array = ps.getConnection().createArrayOf("uuid", unique.toArray());
                    ps.setArray(1, array);
                },
                (ResultSet rs) -> {
                    UUID postId = rs.getObject("post_id", UUID.class);
                    List<PostTagResp> list = result.computeIfAbsent(postId, key -> new ArrayList<>());
                    list.add(new PostTagResp(rs.getObject("id", UUID.class), rs.getString("name")));
                });
        return result;
    }

    private FeedRow mapFeedRow(ResultSet rs) throws SQLException {
        String postType = rs.getString("post_type");
        String cover =
                resolveCover(postType, rs.getString("cover_url"), rs.getString("thumb_url"), rs.getString("raw_url"));
        return new FeedRow(
                rs.getObject("id", UUID.class),
                rs.getString("title"),
                cover,
                postType,
                new PostAuthorResp(
                        rs.getObject("author_id", UUID.class), rs.getString("nickname"), rs.getString("avatar_url")),
                new PostStatsResp(
                        rs.getInt("like_count"),
                        rs.getInt("collect_count"),
                        rs.getInt("comment_count"),
                        rs.getInt("rating_count"),
                        rs.getBigDecimal("rating_avg")),
                formatTimestamp(rs.getObject("created_at", OffsetDateTime.class)));
    }

    private DetailRow mapDetailRow(ResultSet rs) throws SQLException {
        UUID authorId = rs.getObject("author_id", UUID.class);
        return new DetailRow(
                rs.getObject("id", UUID.class),
                rs.getString("title"),
                rs.getString("content"),
                rs.getString("post_type"),
                rs.getString("visibility"),
                rs.getString("status"),
                authorId,
                new PostAuthorResp(authorId, rs.getString("nickname"), rs.getString("avatar_url")),
                new PostStatsResp(
                        rs.getInt("like_count"),
                        rs.getInt("collect_count"),
                        rs.getInt("comment_count"),
                        rs.getInt("rating_count"),
                        rs.getBigDecimal("rating_avg")),
                rs.getInt("rating_count"),
                rs.getBigDecimal("rating_avg"),
                formatTimestamp(rs.getObject("created_at", OffsetDateTime.class)));
    }

    private PostMediaResp mapMedia(ResultSet rs) throws SQLException {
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

    /** 纯文本作品没有封面；图文优先缩略图，视频优先封面，逐级回退到原始地址。 */
    private static String resolveCover(String postType, String coverUrl, String thumbUrl, String rawUrl) {
        if ("TEXT".equals(postType)) {
            return null;
        }
        if ("VIDEO".equals(postType)) {
            return firstNonNull(coverUrl, thumbUrl, rawUrl);
        }
        return firstNonNull(thumbUrl, rawUrl, coverUrl);
    }

    private static String firstNonNull(String... candidates) {
        for (String candidate : candidates) {
            if (candidate != null && !candidate.isBlank()) {
                return candidate;
            }
        }
        return null;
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

    private static String formatTimestamp(OffsetDateTime value) {
        return value == null ? null : value.toInstant().toString();
    }

    /** 发现流投影的中间结果，避免把公开 DTO 当内部载体。 */
    private record FeedRow(
            UUID postId,
            String title,
            String coverUrl,
            String contentType,
            PostAuthorResp author,
            PostStatsResp stats,
            String createdAt) {

        PostSummaryResp toSummary(List<PostTagResp> tags) {
            return new PostSummaryResp(postId, title, coverUrl, contentType, author, tags, stats, createdAt);
        }
    }

    private record DetailRow(
            UUID postId,
            String title,
            String content,
            String postType,
            String visibility,
            String status,
            UUID authorId,
            PostAuthorResp author,
            PostStatsResp stats,
            int ratingCount,
            BigDecimal ratingAvg,
            String createdAt) {}
}
