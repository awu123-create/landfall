package com.landfall.module.post.internal;

import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.common.api.PageQuery;
import com.landfall.common.api.PageResult;
import com.landfall.module.post.PostAccessPolicy;
import com.landfall.module.recommendation.PostRecommendationRanker;
import com.landfall.module.recommendation.RecommendationCandidate;
import com.landfall.module.social.MutualFollowDirectory;
import java.math.BigDecimal;
import java.sql.Array;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 包 3 的作品只读查询：发现流、多维检索与详情聚合。
 *
 * <p>可见性口径与 {@link PostAccessPolicy#canView} 保持一致：本类只负责把它翻译成 SQL 谓词，
 * 判定语义仍以策略类为准，两者由 {@code PostReadIT#visibilityPolicyAndSqlAgree} 对拍防漂移。
 *
 * <p>可见性边界：公开流出 {@code PUBLIC}、作者本人的作品，以及访问者与作者**互相关注**时的
 * {@code FRIENDS} 作品；互关判定统一走包 5 的 {@link MutualFollowDirectory} 门面，不跨模块读
 * {@code user_follows}。
 */
@Service
public class PostQueryService {

    private static final ZoneId ASIA_SHANGHAI = ZoneId.of("Asia/Shanghai");

    /**
     * 公开可见性谓词模板（{@code %s} 为互关作者 UUID 数组字面量）。
     *
     * <p>{@code ?::uuid} 为当前访问者；游客传 {@code null}，此时 {@code p.author_id = NULL} 恒为假，
     * 等价于「只看 PUBLIC」。FRIENDS 分支只在访问者与作者互关时放行，互关集合为空时
     * {@code ANY(ARRAY[]::uuid[])} 恒为假。
     */
    private static final String VISIBILITY_PREDICATE =
            """
            (p.visibility = 'PUBLIC'
             OR p.author_id = ?::uuid
             OR (p.visibility = 'FRIENDS' AND p.author_id = ANY(%s)))
            """;

    /** 互关候选作者来源：只取「仅好友可见且已发布」作品的作者，避免对全表求互关。 */
    private static final String FRIEND_CANDIDATE_AUTHORS_SQL =
            "SELECT DISTINCT author_id FROM posts WHERE visibility = 'FRIENDS' AND status = 'PUBLISHED'";

    private static final String TOP_RATED_MIN_RATINGS = "p.rating_count >= 3";
    private static final int RECOMMEND_CANDIDATE_LIMIT = 500;

    private static final String PAGE_SQL_TEMPLATE =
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
                    ORDER BY m.sort_order, m.created_at, m.id
                    LIMIT 1
              ) media ON TRUE
             WHERE %s
             ORDER BY %s
             LIMIT ? OFFSET ?
            """;

    private static final String COUNT_SQL_TEMPLATE = "SELECT count(*) FROM posts p WHERE %s";

    private static final String MINE_WHERE = "p.author_id = ?::uuid AND p.status <> 'DELETED'";

    private static final String MINE_COUNT_SQL = "SELECT count(*) FROM posts p WHERE " + MINE_WHERE;

    private static final String MINE_SQL_TEMPLATE =
            """
            SELECT p.id, p.author_id, p.title, p.post_type, p.created_at, p.visibility, p.status,
                   p.like_count, p.collect_count, p.comment_count, p.rating_count, p.rating_avg,
                   u.nickname, u.avatar_url,
                   media.cover_url, media.thumb_url, media.raw_url
              FROM posts p
              JOIN sys_user u ON u.id = p.author_id
              LEFT JOIN LATERAL (
                   SELECT m.cover_url, m.thumb_url, m.raw_url
                     FROM media_assets m
                    WHERE m.post_id = p.id
                    ORDER BY m.sort_order, m.created_at, m.id
                    LIMIT 1
              ) media ON TRUE
             WHERE %s
             ORDER BY p.created_at DESC, p.id DESC
             LIMIT ? OFFSET ?
            """;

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

    private static final String TAG_FILTER_SQL =
            " AND EXISTS (SELECT 1 FROM post_tags pt WHERE pt.post_id = p.id AND pt.tag_id = ?::uuid)";

    private final JdbcTemplate jdbcTemplate;
    private final PostAccessPolicy postAccessPolicy;
    private final MutualFollowDirectory mutualFollowDirectory;
    private final PostRecommendationRanker postRecommendationRanker;

    PostQueryService(
            JdbcTemplate jdbcTemplate,
            PostAccessPolicy postAccessPolicy,
            MutualFollowDirectory mutualFollowDirectory,
            PostRecommendationRanker postRecommendationRanker) {
        this.jdbcTemplate = jdbcTemplate;
        this.postAccessPolicy = postAccessPolicy;
        this.mutualFollowDirectory = mutualFollowDirectory;
        this.postRecommendationRanker = postRecommendationRanker;
    }

    /** 发现流分页；{@code authorId} 非空时只出该作者的作品（个人主页作品区用）。 */
    @Transactional(readOnly = true)
    public PageResult<PostSummaryResp> listFeed(UUID viewerId, UUID authorId, PageQuery pageQuery, PostSort sort) {
        String viewer = toViewerParam(viewerId);
        String baseWhere = "p.status = 'PUBLISHED' AND " + visibilityPredicate(viewerId);
        // 游客时 viewer 为 null，List.of 不接受 null，必须用允许 null 元素的列表。
        List<Object> baseArgs = new ArrayList<>();
        baseArgs.add(viewer);
        if (authorId != null) {
            baseWhere = baseWhere + " AND p.author_id = ?::uuid";
            baseArgs.add(authorId.toString());
        }

        if (sort == PostSort.TOP_RATED) {
            // 契约：默认要求评分人数 >= 3；全站无满足者时降级放宽，而不是返回空列表。
            String ratedWhere = baseWhere + " AND " + TOP_RATED_MIN_RATINGS;
            if (count(ratedWhere, baseArgs) > 0) {
                return queryPage(viewerId, ratedWhere, baseArgs, pageQuery, sort);
            }
        }
        return queryPage(viewerId, baseWhere, baseArgs, pageQuery, sort);
    }

    /** 关注流分页：只出已关注作者的作品；FRIENDS 仍按互关可见性放开。 */
    @Transactional(readOnly = true)
    public PageResult<PostSummaryResp> listFollowingFeed(UUID viewerId, PageQuery pageQuery, PostSort sort) {
        java.util.Set<UUID> followed = mutualFollowDirectory.findFollowingUserIds(viewerId);
        if (followed.isEmpty()) {
            return PageResult.of(java.util.List.of(), pageQuery, 0);
        }
        String where = "p.status = 'PUBLISHED' AND " + visibilityPredicate(viewerId) + " AND p.author_id = ANY("
                + uuidArray(followed) + ")";
        java.util.List<Object> args = new java.util.ArrayList<>();
        args.add(toViewerParam(viewerId));
        return queryPage(viewerId, where, args, pageQuery, sort);
    }

    private static String uuidArray(java.util.Collection<UUID> ids) {
        String joined = ids.stream().map(id -> "'" + id + "'").collect(java.util.stream.Collectors.joining(","));
        return "ARRAY[" + joined + "]::uuid[]";
    }

    /** 多维检索：关键词 / 多标签 AND / 发布日期区间 / 内容形态。 */
    @Transactional(readOnly = true)
    public PageResult<PostSummaryResp> search(
            UUID viewerId, PostSearchCriteria criteria, PageQuery pageQuery, PostSort sort) {
        if (criteria.isEmpty()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "至少需要一个筛选条件");
        }

        StringBuilder where = new StringBuilder("p.status = 'PUBLISHED' AND ").append(visibilityPredicate(viewerId));
        List<Object> args = new ArrayList<>();
        args.add(toViewerParam(viewerId));

        if (criteria.keyword() != null && !criteria.keyword().isBlank()) {
            String like = "%" + criteria.keyword().strip() + "%";
            where.append(" AND (p.title ILIKE ? OR p.content ILIKE ?)");
            args.add(like);
            args.add(like);
        }
        if (criteria.tagIds() != null) {
            for (UUID tagId : criteria.tagIds()) {
                where.append(TAG_FILTER_SQL);
                args.add(tagId.toString());
            }
        }
        if (criteria.from() != null) {
            where.append(" AND p.created_at >= ?::timestamptz");
            args.add(startOfDay(criteria.from()));
        }
        if (criteria.to() != null) {
            // 左闭右开：to 当日整天包含在内，故取次日零点做开区间上界。
            where.append(" AND p.created_at < ?::timestamptz");
            args.add(startOfDay(criteria.to().plusDays(1)));
        }
        if (criteria.contentType() != null && !criteria.contentType().isBlank()) {
            where.append(" AND p.post_type = ?");
            args.add(criteria.contentType().strip().toUpperCase(java.util.Locale.ROOT));
        }

        return queryPage(viewerId, where.toString(), args, pageQuery, sort);
    }

    /** 详情聚合；无权查看与不存在返回同一错误码，防存在性探测。 */
    @Transactional(readOnly = true)
    public PostDetailResp getDetail(UUID viewerId, UUID postId) {
        List<DetailRow> rows = jdbcTemplate.query(DETAIL_SQL, (rs, rowNum) -> mapDetailRow(rs), postId.toString());
        if (rows.isEmpty()) {
            throw new BusinessException(ErrorCode.POST_NOT_FOUND);
        }

        DetailRow row = rows.get(0);
        // 互关判定走包 5 的公开门面，不跨模块读 user_follows。
        boolean mutualFollow = mutualFollowDirectory.isMutualFollow(viewerId, row.authorId());
        boolean canView = postAccessPolicy.canView(
                toViewerParam(viewerId), row.authorId().toString(), row.status(), row.visibility(), mutualFollow);
        if (!canView) {
            throw new BusinessException(ErrorCode.POST_NOT_FOUND);
        }

        List<PostTagResp> tags = loadTags(List.of(row.postId())).getOrDefault(row.postId(), List.of());
        List<PostMediaResp> media = jdbcTemplate.query(MEDIA_SQL, (rs, rowNum) -> mapMedia(rs), postId.toString());

        boolean followingAuthor = viewerId != null && mutualFollowDirectory.isFollowing(viewerId, row.authorId());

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
                // 点赞/收藏/评分依赖包 4；单向关注状态来自包 5 的互关门面。
                viewerId == null ? null : new PostViewerStateResp(null, null, followingAuthor, mutualFollow, null));
    }

    /** 「我的作品」：当前用户自己的全部作品，含私密与已下架，排除逻辑删除。 */
    @Transactional(readOnly = true)
    public PageResult<MyPostSummaryResp> listMine(UUID authorId, PageQuery pageQuery) {
        Long counted = jdbcTemplate.queryForObject(MINE_COUNT_SQL, Long.class, authorId.toString());
        long total = counted == null ? 0L : counted;
        if (total == 0) {
            return PageResult.of(List.of(), pageQuery, 0);
        }

        String sql = MINE_SQL_TEMPLATE.formatted(MINE_WHERE);
        List<MyRow> rows = jdbcTemplate.query(
                sql, (rs, rowNum) -> mapMyRow(rs), authorId.toString(), pageQuery.pageSize(), pageQuery.offset());

        Map<UUID, List<PostTagResp>> tagsByPost =
                loadTags(rows.stream().map(MyRow::postId).toList());
        List<MyPostSummaryResp> items = rows.stream()
                .map(row -> row.toResp(tagsByPost.getOrDefault(row.postId(), List.of())))
                .toList();
        return PageResult.of(items, pageQuery, total);
    }

    /** 可见性谓词：把「当前访问者的互关作者集合」拼成 SQL 数组字面量后代入模板。 */
    private String visibilityPredicate(UUID viewerId) {
        return VISIBILITY_PREDICATE.formatted(mutualFollowArray(viewerId));
    }

    /**
     * 互关作者 UUID 数组字面量。
     *
     * <p>只对「仅好友可见且已发布」作品的作者求互关，避免对全表求交集；空集时返回
     * {@code ARRAY[]::uuid[]}，使 {@code ANY(...)} 恒为假。元素来自 UUID 对象字符串化，
     * 不接受外部原始输入。
     */
    private String mutualFollowArray(UUID viewerId) {
        if (viewerId == null) {
            return "ARRAY[]::uuid[]";
        }
        List<UUID> candidates =
                jdbcTemplate.query(FRIEND_CANDIDATE_AUTHORS_SQL, (rs, rowNum) -> rs.getObject("author_id", UUID.class));
        Set<UUID> mutual = mutualFollowDirectory.findMutualFollows(viewerId, candidates);
        if (mutual.isEmpty()) {
            return "ARRAY[]::uuid[]";
        }
        String joined = mutual.stream().map(id -> "'" + id + "'").collect(java.util.stream.Collectors.joining(","));
        return "ARRAY[" + joined + "]::uuid[]";
    }

    private PageResult<PostSummaryResp> queryPage(
            UUID viewerId, String where, List<Object> whereArgs, PageQuery pageQuery, PostSort sort) {
        long total = count(where, whereArgs);
        if (total == 0) {
            return PageResult.of(List.of(), pageQuery, 0);
        }
        if (sort == PostSort.RECOMMEND) {
            return queryRecommendedPage(viewerId, where, whereArgs, pageQuery, total);
        }
        return queryOrderedPage(where, whereArgs, pageQuery, sort, total);
    }

    private PageResult<PostSummaryResp> queryOrderedPage(
            String where, List<Object> whereArgs, PageQuery pageQuery, PostSort sort, long total) {
        List<Object> args = new ArrayList<>(whereArgs);
        args.add(pageQuery.pageSize());
        args.add(pageQuery.offset());

        String sql = PAGE_SQL_TEMPLATE.formatted(where, sort.orderByClause());
        List<FeedRow> rows = jdbcTemplate.query(sql, (rs, rowNum) -> mapFeedRow(rs), args.toArray());

        Map<UUID, List<PostTagResp>> tagsByPost =
                loadTags(rows.stream().map(FeedRow::postId).toList());
        List<PostSummaryResp> items = rows.stream()
                .map(row -> row.toSummary(tagsByPost.getOrDefault(row.postId(), List.of())))
                .toList();

        return PageResult.of(items, pageQuery, total);
    }

    private PageResult<PostSummaryResp> queryRecommendedPage(
            UUID viewerId, String where, List<Object> whereArgs, PageQuery pageQuery, long total) {
        if (pageQuery.offset() >= RECOMMEND_CANDIDATE_LIMIT) {
            return queryOrderedPage(where, whereArgs, pageQuery, PostSort.LATEST, total);
        }

        List<Object> candidateArgs = new ArrayList<>(whereArgs);
        candidateArgs.add(RECOMMEND_CANDIDATE_LIMIT);
        candidateArgs.add(0);

        String sql = PAGE_SQL_TEMPLATE.formatted(where, PostSort.LATEST.orderByClause());
        List<FeedRow> candidateRows = jdbcTemplate.query(sql, (rs, rowNum) -> mapFeedRow(rs), candidateArgs.toArray());
        if (candidateRows.isEmpty()) {
            return PageResult.of(List.of(), pageQuery, total);
        }

        Map<UUID, Double> interactedPostWeights = postRecommendationRanker.loadUserInteractedPostWeights(viewerId);
        List<UUID> postIdsForTags = new ArrayList<>(candidateRows.size() + interactedPostWeights.size());
        Map<UUID, FeedRow> rowsById = new HashMap<>(candidateRows.size() * 2);
        for (FeedRow row : candidateRows) {
            postIdsForTags.add(row.postId());
            rowsById.put(row.postId(), row);
        }
        postIdsForTags.addAll(interactedPostWeights.keySet());

        Map<UUID, List<PostTagResp>> tagsByPost = loadTags(postIdsForTags);
        Map<UUID, Double> preferredTagWeights = new HashMap<>();
        for (Map.Entry<UUID, Double> entry : interactedPostWeights.entrySet()) {
            for (PostTagResp tag : tagsByPost.getOrDefault(entry.getKey(), List.of())) {
                preferredTagWeights.merge(tag.tagId(), entry.getValue(), Double::sum);
            }
        }

        List<RecommendationCandidate> candidates = candidateRows.stream()
                .map(row -> {
                    Set<UUID> tagIds = tagsByPost.getOrDefault(row.postId(), List.of()).stream()
                            .map(PostTagResp::tagId)
                            .collect(Collectors.toSet());
                    return new RecommendationCandidate(
                            row.postId(),
                            row.stats().likeCount(),
                            row.stats().collectCount(),
                            row.stats().commentCount(),
                            row.stats().ratingCount(),
                            row.stats().ratingAvg(),
                            row.createdAtInstant(),
                            tagIds);
                })
                .toList();

        List<UUID> rankedIds = postRecommendationRanker.rank(candidates, preferredTagWeights);
        int fromIndex = Math.toIntExact(pageQuery.offset());
        if (fromIndex >= rankedIds.size()) {
            return PageResult.of(List.of(), pageQuery, total);
        }
        int toIndex = Math.min(fromIndex + pageQuery.pageSize(), rankedIds.size());
        List<PostSummaryResp> items = rankedIds.subList(fromIndex, toIndex).stream()
                .map(postId -> rowsById.get(postId).toSummary(tagsByPost.getOrDefault(postId, List.of())))
                .toList();

        return PageResult.of(items, pageQuery, total);
    }

    private long count(String where, List<Object> args) {
        Long counted = jdbcTemplate.queryForObject(COUNT_SQL_TEMPLATE.formatted(where), Long.class, args.toArray());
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
        OffsetDateTime createdAt = rs.getObject("created_at", OffsetDateTime.class);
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
                formatTimestamp(createdAt),
                createdAt == null ? Instant.EPOCH : createdAt.toInstant());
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

    private MyRow mapMyRow(ResultSet rs) throws SQLException {
        String postType = rs.getString("post_type");
        String cover =
                resolveCover(postType, rs.getString("cover_url"), rs.getString("thumb_url"), rs.getString("raw_url"));
        UUID authorId = rs.getObject("author_id", UUID.class);
        return new MyRow(
                rs.getObject("id", UUID.class),
                rs.getString("title"),
                cover,
                postType,
                new PostAuthorResp(authorId, rs.getString("nickname"), rs.getString("avatar_url")),
                new PostStatsResp(
                        rs.getInt("like_count"),
                        rs.getInt("collect_count"),
                        rs.getInt("comment_count"),
                        rs.getInt("rating_count"),
                        rs.getBigDecimal("rating_avg")),
                formatTimestamp(rs.getObject("created_at", OffsetDateTime.class)),
                rs.getString("visibility"),
                rs.getString("status"));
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

    private static String toViewerParam(UUID viewerId) {
        return viewerId == null ? null : viewerId.toString();
    }

    private static OffsetDateTime startOfDay(LocalDate date) {
        return date.atStartOfDay(ASIA_SHANGHAI).toOffsetDateTime();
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
    private record MyRow(
            UUID postId,
            String title,
            String coverUrl,
            String contentType,
            PostAuthorResp author,
            PostStatsResp stats,
            String createdAt,
            String visibility,
            String status) {

        MyPostSummaryResp toResp(List<PostTagResp> tags) {
            return new MyPostSummaryResp(
                    postId, title, coverUrl, contentType, author, tags, stats, createdAt, visibility, status);
        }
    }

    private record FeedRow(
            UUID postId,
            String title,
            String coverUrl,
            String contentType,
            PostAuthorResp author,
            PostStatsResp stats,
            String createdAt,
            Instant createdAtInstant) {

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
