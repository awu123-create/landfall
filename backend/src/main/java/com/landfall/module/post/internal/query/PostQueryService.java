package com.landfall.module.post.internal.query;

import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.common.api.PageQuery;
import com.landfall.common.api.PageResult;
import com.landfall.common.persistence.SqlPatterns;
import com.landfall.module.auth.UserDirectory;
import com.landfall.module.auth.UserSummary;
import com.landfall.module.media.MediaAssetQuery;
import com.landfall.module.post.PostAccessPolicy;
import com.landfall.module.post.PostInteractionSupport;
import com.landfall.module.post.PostViewerInteractionLookup;
import com.landfall.module.post.PostViewerInteractionState;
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
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 包 3 的作品只读查询：发现流、多维检索与详情聚合。
 *
 * <p>可见性口径与 {@link PostAccessPolicy#canView} 保持一致：本类只负责把它翻译成 SQL 谓词，
 * 判定语义仍以策略类为准，两者由 {@code PostReadIT#visibilityPolicyAndSqlAgree} 对拍防漂移。
 *
 * <p>可见性边界：公开流出 {@code PUBLIC}、作者本人的作品，以及访问者与作者**互相关注**时的
 * {@code FRIENDS} 作品；互关判定统一走包 5 的 {@link MutualFollowDirectory} 门面（单条索引自连接），
 * 不跨模块读 {@code user_follows}，也不对 {@code FRIENDS} 作者做全表扫描。列表与详情只查
 * {@code posts}，作者昵称头像由 {@link UserDirectory} 批量回填，已注销作者回退占位昵称。
 *
 * <p>读路径统一使用 {@code REPEATABLE_READ} 快照：可见性判定与后续媒体预签名地址读取同一事务快照。
 */
@Service
public class PostQueryService {

    private static final ZoneId ASIA_SHANGHAI = ZoneId.of("Asia/Shanghai");

    /**
     * 公开可见性谓词模板：{@code ?::uuid} 为当前访问者（游客传 {@code null}，此时 {@code p.author_id = NULL}
     * 恒为假，等价于「只看 PUBLIC」）；{@code ?::uuid[]} 为访问者的互关作者集合（参数绑定，不拼字面量）。
     */
    private static final String VISIBILITY_PREDICATE =
            """
            (p.visibility = 'PUBLIC'
             OR p.author_id = ?::uuid
             OR (p.visibility = 'FRIENDS' AND p.author_id = ANY(?::uuid[])))
            """;

    private static final String TOP_RATED_MIN_RATINGS = "p.rating_count >= 3";
    private static final int RECOMMEND_CANDIDATE_LIMIT = 500;

    private static final String PAGE_SQL_TEMPLATE =
            """
            SELECT p.id, p.author_id, p.title, p.post_type, p.created_at,
                   p.like_count, p.collect_count, p.comment_count, p.rating_count, p.rating_avg
              FROM posts p
             WHERE %s
             ORDER BY %s
             LIMIT ? OFFSET ?
            """;

    private static final String COUNT_SQL_TEMPLATE = "SELECT count(*) FROM posts p WHERE %s";

    /**
     * 公开热门标签聚合：只统计 {@code PUBLISHED + PUBLIC} 作品上的标签引用，
     * 私密、仅好友可见、已下架与已删除作品一概不计，避免借标签暴露非公开内容。
     */
    private static final String HOT_TAGS_SQL =
            """
            SELECT t.id, t.name, count(*) AS post_count
              FROM post_tags pt
              JOIN tags t ON t.id = pt.tag_id
              JOIN posts p ON p.id = pt.post_id
             WHERE p.status = 'PUBLISHED' AND p.visibility = 'PUBLIC'
             GROUP BY t.id, t.name
             ORDER BY post_count DESC, t.name ASC
             LIMIT ?
            """;

    private static final String MINE_WHERE = "p.author_id = ?::uuid AND p.status <> 'DELETED'";

    private static final String MINE_COUNT_SQL = "SELECT count(*) FROM posts p WHERE " + MINE_WHERE;

    private static final String MINE_SQL_TEMPLATE =
            """
            SELECT p.id, p.author_id, p.title, p.post_type, p.created_at, p.visibility, p.status,
                   p.like_count, p.collect_count, p.comment_count, p.rating_count, p.rating_avg
              FROM posts p
             WHERE %s
             ORDER BY p.created_at DESC, p.id DESC
             LIMIT ? OFFSET ?
            """;

    private static final String DETAIL_SQL =
            """
            SELECT p.id, p.title, p.content, p.post_type, p.visibility, p.status,
                   p.created_at, p.like_count, p.collect_count, p.comment_count,
                   p.rating_count, p.rating_avg, p.author_id
              FROM posts p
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

    private static final String TAG_FILTER_SQL =
            " AND EXISTS (SELECT 1 FROM post_tags pt WHERE pt.post_id = p.id AND pt.tag_id = ?::uuid)";

    private final JdbcTemplate jdbcTemplate;
    private final PostAccessPolicy postAccessPolicy;
    private final MutualFollowDirectory mutualFollowDirectory;
    private final PostRecommendationRanker postRecommendationRanker;
    private final MediaAssetQuery mediaAssetQuery;
    private final UserDirectory userDirectory;
    private final PostViewerInteractionLookup postViewerInteractionLookup;
    private final PostInteractionSupport postInteractionSupport;

    PostQueryService(
            JdbcTemplate jdbcTemplate,
            PostAccessPolicy postAccessPolicy,
            MutualFollowDirectory mutualFollowDirectory,
            PostRecommendationRanker postRecommendationRanker,
            MediaAssetQuery mediaAssetQuery,
            UserDirectory userDirectory,
            PostViewerInteractionLookup postViewerInteractionLookup,
            PostInteractionSupport postInteractionSupport) {
        this.jdbcTemplate = jdbcTemplate;
        this.postAccessPolicy = postAccessPolicy;
        this.mutualFollowDirectory = mutualFollowDirectory;
        this.postRecommendationRanker = postRecommendationRanker;
        this.mediaAssetQuery = mediaAssetQuery;
        this.userDirectory = userDirectory;
        this.postViewerInteractionLookup = postViewerInteractionLookup;
        this.postInteractionSupport = postInteractionSupport;
    }

    /** 发现流分页；{@code authorId} 非空时只出该作者的作品（个人主页作品区用）。 */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PageResult<PostSummaryResp> listFeed(UUID viewerId, UUID authorId, PageQuery pageQuery, PostSort sort) {
        String where = "p.status = 'PUBLISHED' AND " + VISIBILITY_PREDICATE;
        List<Object> baseArgs = visibilityArgs(viewerId);
        if (authorId != null) {
            where = where + " AND p.author_id = ?::uuid";
            baseArgs.add(authorId.toString());
        }
        return queryPage(viewerId, where, baseArgs, pageQuery, sort);
    }

    /** 关注流分页：只出已关注作者的作品；FRIENDS 仍按互关可见性放开。 */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PageResult<PostSummaryResp> listFollowingFeed(UUID viewerId, PageQuery pageQuery, PostSort sort) {
        Set<UUID> followed = mutualFollowDirectory.findFollowingUserIds(viewerId);
        if (followed.isEmpty()) {
            return PageResult.of(List.of(), pageQuery, 0);
        }
        String where = "p.status = 'PUBLISHED' AND " + VISIBILITY_PREDICATE + " AND p.author_id = ANY(?::uuid[])";
        List<Object> args = visibilityArgs(viewerId);
        args.add(new UuidArrayArg(followed));
        return queryPage(viewerId, where, args, pageQuery, sort);
    }

    /** 多维检索：关键词 / 多标签 AND / 发布日期区间 / 内容形态。 */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PageResult<PostSummaryResp> search(
            UUID viewerId, PostSearchCriteria criteria, PageQuery pageQuery, PostSort sort) {
        if (criteria.isEmpty()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "至少需要一个筛选条件");
        }
        if (criteria.from() != null && criteria.to() != null && criteria.from().isAfter(criteria.to())) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "开始日期不能晚于结束日期");
        }
        String contentType = normalizeContentType(criteria.contentType());

        StringBuilder where = new StringBuilder("p.status = 'PUBLISHED' AND ").append(VISIBILITY_PREDICATE);
        List<Object> args = visibilityArgs(viewerId);

        String keywordPattern = SqlPatterns.containsIlike(criteria.keyword());
        if (keywordPattern != null) {
            where.append(" AND (p.title ILIKE ? ESCAPE '\\' OR COALESCE(p.content, '') ILIKE ? ESCAPE '\\')");
            args.add(keywordPattern);
            args.add(keywordPattern);
        }
        Set<UUID> tagIds = normalizeTagIds(criteria.tagIds());
        if (!tagIds.isEmpty()) {
            for (UUID tagId : tagIds) {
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
        if (contentType != null) {
            where.append(" AND p.post_type = ?");
            args.add(contentType);
        }

        return queryPage(viewerId, where.toString(), args, pageQuery, sort);
    }

    /** 详情聚合；无权查看与不存在返回同一错误码，防存在性探测。 */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PostDetailResp getDetail(UUID viewerId, UUID postId) {
        List<DetailRow> rows = query(DETAIL_SQL, List.of(postId.toString()), this::mapDetailRow);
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
        // 可见性判定通过后才读取媒体与互动状态；作者已注销（软删）按不存在处理。
        Map<UUID, UserSummary> authors = userDirectory.findAllByIds(List.of(row.authorId()));
        UserSummary author = authors.get(row.authorId());
        if (author == null) {
            throw new BusinessException(ErrorCode.POST_NOT_FOUND);
        }

        List<PostTagResp> tags = loadTags(List.of(row.postId())).getOrDefault(row.postId(), List.of());
        List<PostMediaResp> media = mediaAssetQuery.findByPostId(postId).stream()
                .map(PostMediaResp::from)
                .toList();

        boolean followingAuthor = mutualFollowDirectory.isFollowing(viewerId, row.authorId());
        PostViewerStateResp currentUser = null;
        if (viewerId != null) {
            PostViewerInteractionState state = postViewerInteractionLookup.lookup(viewerId, postId);
            currentUser = new PostViewerStateResp(
                    state.liked(), state.collected(), followingAuthor, mutualFollow, state.myRating());
        }

        return new PostDetailResp(
                row.postId(),
                row.title(),
                row.content(),
                coverOf(row.postType(), media),
                row.postType(),
                new PostAuthorResp(row.authorId(), author.nickname(), author.avatarUrl()),
                tags,
                media,
                row.stats(),
                new PostRatingResp(row.ratingAvg(), row.ratingCount()),
                row.createdAt(),
                currentUser);
    }

    /** 「我的作品」：当前用户自己的全部作品，含私密与已下架，排除逻辑删除。 */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PageResult<MyPostSummaryResp> listMine(UUID authorId, PageQuery pageQuery) {
        Long counted = jdbcTemplate.queryForObject(MINE_COUNT_SQL, Long.class, authorId.toString());
        long total = counted == null ? 0L : counted;
        if (total == 0) {
            return PageResult.of(List.of(), pageQuery, 0);
        }

        String sql = MINE_SQL_TEMPLATE.formatted(MINE_WHERE);
        List<Object> args = new ArrayList<>();
        args.add(authorId.toString());
        args.add(pageQuery.pageSize());
        args.add(pageQuery.offset());
        List<MyRow> rows = query(sql, args, this::mapMyRow);

        Map<UUID, List<PostTagResp>> tagsByPost =
                loadTags(rows.stream().map(MyRow::postId).toList());
        Map<UUID, String> coversByPost = mediaAssetQuery.findCoverUrlsByPostIds(
                rows.stream().map(MyRow::postId).toList());
        Map<UUID, UserSummary> authors = userDirectory.findAllByIds(
                rows.stream().map(MyRow::authorId).distinct().toList());
        List<MyPostSummaryResp> items = rows.stream()
                .map(row -> row.toResp(
                        authorOf(authors, row.authorId()),
                        tagsByPost.getOrDefault(row.postId(), List.of()),
                        coversByPost.get(row.postId())))
                .toList();
        return PageResult.of(items, pageQuery, total);
    }

    /**
     * 统一分页入口：{@code TOP_RATED} 在此统一降级——当前筛选下评分人数 {@code >= 3} 的作品数为 0 时
     * 自动去掉门槛限制，保证发现流、关注流与检索三条链路行为一致，不返回空列表。
     */
    /** 公开热门标签：按关联的已发布公开作品数倒序，同数按标签名升序。 */
    @Transactional(readOnly = true)
    public List<PublicTagResp> listHotTags(int limit) {
        return jdbcTemplate.query(
                HOT_TAGS_SQL,
                (rs, rowNum) -> new PublicTagResp(
                        rs.getObject("id", UUID.class), rs.getString("name"), rs.getLong("post_count")),
                limit);
    }

    private PageResult<PostSummaryResp> queryPage(
            UUID viewerId, String where, List<Object> whereArgs, PageQuery pageQuery, PostSort sort) {
        if (sort == PostSort.TOP_RATED) {
            long ratedTotal = count(where + " AND " + TOP_RATED_MIN_RATINGS, whereArgs);
            if (ratedTotal > 0) {
                return queryOrderedPage(
                        where + " AND " + TOP_RATED_MIN_RATINGS, whereArgs, pageQuery, sort, ratedTotal);
            }
        }
        long total = count(where, whereArgs);
        if (total == 0) {
            return PageResult.of(List.of(), pageQuery, 0);
        }
        if (sort == PostSort.RECOMMEND) {
            return queryRecommendedPage(viewerId, where, whereArgs, pageQuery, total);
        }
        return queryOrderedPage(where, whereArgs, pageQuery, sort, total);
    }

    private List<Object> visibilityArgs(UUID viewerId) {
        // 游客时 viewer 为 null；互关集合参数化绑定，杜绝任何外部输入拼进 SQL。
        List<Object> args = new ArrayList<>();
        args.add(toViewerParam(viewerId));
        args.add(new UuidArrayArg(mutualFollowDirectory.findMutualFollowUserIds(viewerId)));
        return args;
    }

    private PageResult<PostSummaryResp> queryOrderedPage(
            String where, List<Object> whereArgs, PageQuery pageQuery, PostSort sort, long total) {
        List<Object> args = new ArrayList<>(whereArgs);
        args.add(pageQuery.pageSize());
        args.add(pageQuery.offset());

        String sql = PAGE_SQL_TEMPLATE.formatted(where, sort.orderByClause());
        List<FeedRow> rows = query(sql, args, this::mapFeedRow);
        return assembleSummaryPage(rows, pageQuery, total);
    }

    private PageResult<PostSummaryResp> assembleSummaryPage(List<FeedRow> rows, PageQuery pageQuery, long total) {
        Map<UUID, List<PostTagResp>> tagsByPost =
                loadTags(rows.stream().map(FeedRow::postId).toList());
        // 只对当前页切片出的作品批量查封面，不对全表候选集签名
        Map<UUID, String> coversByPost = mediaAssetQuery.findCoverUrlsByPostIds(
                rows.stream().map(FeedRow::postId).toList());
        Map<UUID, UserSummary> authors = userDirectory.findAllByIds(
                rows.stream().map(FeedRow::authorId).distinct().toList());
        List<PostSummaryResp> items = rows.stream()
                .map(row -> row.toSummary(
                        authorOf(authors, row.authorId()),
                        tagsByPost.getOrDefault(row.postId(), List.of()),
                        coversByPost.get(row.postId())))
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

        String candidateSql = PAGE_SQL_TEMPLATE.formatted(where, PostSort.LATEST.orderByClause());
        List<FeedRow> candidateRows = query(candidateSql, candidateArgs, this::mapFeedRow);
        if (candidateRows.isEmpty()) {
            return PageResult.of(List.of(), pageQuery, total);
        }

        Map<UUID, Double> interactedPostWeights = postRecommendationRanker.loadUserInteractedPostWeights(viewerId);
        interactedPostWeights = filterViewableWeights(viewerId, interactedPostWeights);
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
                            .collect(java.util.stream.Collectors.toSet());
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
        int rankedTail = Math.min(fromIndex + pageQuery.pageSize(), rankedIds.size());
        List<UUID> pagePostIds = rankedIds.subList(fromIndex, rankedTail);
        List<FeedRow> pageRows = new ArrayList<>(pagePostIds.size() + 2);
        for (UUID postId : pagePostIds) {
            pageRows.add(rowsById.get(postId));
        }

        // 跨 500 边界补页：排序池不足以铺满当前页且总量超过候选池时，用 LATEST 从 OFFSET 500 补齐剩余条目。
        int deficit = fromIndex + pageQuery.pageSize() - rankedIds.size();
        if (deficit > 0 && total > RECOMMEND_CANDIDATE_LIMIT) {
            List<Object> fillArgs = new ArrayList<>(whereArgs);
            fillArgs.add(deficit);
            fillArgs.add(RECOMMEND_CANDIDATE_LIMIT);
            String fillSql = PAGE_SQL_TEMPLATE.formatted(where, PostSort.LATEST.orderByClause());
            pageRows.addAll(query(fillSql, fillArgs, this::mapFeedRow));
        }
        pageRows.removeIf(java.util.Objects::isNull);
        return assembleSummaryPage(pageRows, pageQuery, total);
    }

    /** 推荐标签权重只取当前访问者仍可查看的已互动作品，防他人作品转私密后的标签侧信道。 */
    private Map<UUID, Double> filterViewableWeights(UUID viewerId, Map<UUID, Double> weights) {
        if (weights.isEmpty()) {
            return weights;
        }
        Set<UUID> viewableIds = postInteractionSupport.filterViewablePostIds(viewerId, weights.keySet());
        if (viewableIds.size() == weights.size()) {
            return weights;
        }
        Map<UUID, Double> filtered = new HashMap<>();
        for (Map.Entry<UUID, Double> entry : weights.entrySet()) {
            if (viewableIds.contains(entry.getKey())) {
                filtered.put(entry.getKey(), entry.getValue());
            }
        }
        return filtered;
    }

    private long count(String where, List<Object> args) {
        Long counted = query(COUNT_SQL_TEMPLATE.formatted(where), args, (rs, rowNum) -> rs.getLong(1)).stream()
                .findFirst()
                .orElse(0L);
        return counted;
    }

    /** 参数绑定执行：{@link UuidArrayArg} 以真实 {@code uuid[]} 数组参数传入，其余按对象绑定。 */
    private <T> List<T> query(String sql, List<Object> args, RowMapper<T> rowMapper) {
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
                ps.setArray(
                        index,
                        ps.getConnection().createArrayOf("uuid", arrayArg.ids().toArray()));
            } else {
                ps.setObject(index, arg);
            }
            index++;
        }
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

    private FeedRow mapFeedRow(ResultSet rs, int rowNum) throws SQLException {
        String postType = rs.getString("post_type");
        OffsetDateTime createdAt = rs.getObject("created_at", OffsetDateTime.class);
        return new FeedRow(
                rs.getObject("id", UUID.class),
                rs.getObject("author_id", UUID.class),
                rs.getString("title"),
                postType,
                new PostStatsResp(
                        rs.getInt("like_count"),
                        rs.getInt("collect_count"),
                        rs.getInt("comment_count"),
                        rs.getInt("rating_count"),
                        rs.getBigDecimal("rating_avg")),
                formatTimestamp(createdAt),
                createdAt == null ? Instant.EPOCH : createdAt.toInstant());
    }

    private DetailRow mapDetailRow(ResultSet rs, int rowNum) throws SQLException {
        return new DetailRow(
                rs.getObject("id", UUID.class),
                rs.getString("title"),
                rs.getString("content"),
                rs.getString("post_type"),
                rs.getString("visibility"),
                rs.getString("status"),
                rs.getObject("author_id", UUID.class),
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

    private MyRow mapMyRow(ResultSet rs, int rowNum) throws SQLException {
        String postType = rs.getString("post_type");
        return new MyRow(
                rs.getObject("id", UUID.class),
                rs.getObject("author_id", UUID.class),
                rs.getString("title"),
                postType,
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

    /** 列表项作者回填：软删等极端未命中回退占位昵称与空头像，不炸列表。 */
    private static PostAuthorResp authorOf(Map<UUID, UserSummary> authors, UUID authorId) {
        UserSummary author = authors.get(authorId);
        if (author == null) {
            return new PostAuthorResp(authorId, "已注销用户", null);
        }
        return new PostAuthorResp(authorId, author.nickname(), author.avatarUrl());
    }

    /** 内容形态过滤只接受封闭值集，越过边界即拒绝，不再透传未知值到 SQL。 */
    private static String normalizeContentType(String contentType) {
        if (contentType == null || contentType.isBlank()) {
            return null;
        }
        String normalized = contentType.strip().toUpperCase(Locale.ROOT);
        return switch (normalized) {
            case "TEXT", "IMAGE", "VIDEO" -> normalized;
            default -> throw new BusinessException(ErrorCode.BAD_REQUEST, "不支持的作品形态");
        };
    }

    /** 检索标签去重并拒绝 null 元素；数量去重后交给 AND 语义的 EXISTS 过滤。 */
    private static Set<UUID> normalizeTagIds(List<UUID> rawTagIds) {
        if (rawTagIds == null || rawTagIds.isEmpty()) {
            return Set.of();
        }
        LinkedHashSet<UUID> unique = new LinkedHashSet<>();
        for (UUID tagId : rawTagIds) {
            if (tagId == null) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "标签 ID 不能为空");
            }
            unique.add(tagId);
        }
        return unique;
    }

    private static String toViewerParam(UUID viewerId) {
        return viewerId == null ? null : viewerId.toString();
    }

    private static OffsetDateTime startOfDay(LocalDate date) {
        return date.atStartOfDay(ASIA_SHANGHAI).toOffsetDateTime();
    }

    /** 详情顶层封面：纯文本无封面；视频取首条封面；图文优先缩略图、无缩略图回退原图。 */
    private static String coverOf(String postType, List<PostMediaResp> media) {
        if ("TEXT".equals(postType) || media.isEmpty()) {
            return null;
        }
        PostMediaResp first = media.get(0);
        if ("VIDEO".equals(postType)) {
            return first.coverUrl();
        }
        return first.coverUrl() != null ? first.coverUrl() : first.rawUrl();
    }

    private static String formatTimestamp(OffsetDateTime value) {
        return value == null ? null : value.toInstant().toString();
    }

    /** 作为 SQL 参数传入的 {@code uuid[]} 集合标记，绑定阶段转为真实数组参数。 */
    private record UuidArrayArg(java.util.Collection<UUID> ids) {}

    /** 发现流投影的中间结果，避免把公开 DTO 当内部载体。 */
    private record MyRow(
            UUID postId,
            UUID authorId,
            String title,
            String contentType,
            PostStatsResp stats,
            String createdAt,
            String visibility,
            String status) {

        MyPostSummaryResp toResp(PostAuthorResp author, List<PostTagResp> tags, String coverUrl) {
            return new MyPostSummaryResp(
                    postId, title, coverUrl, contentType, author, tags, stats, createdAt, visibility, status);
        }
    }

    private record FeedRow(
            UUID postId,
            UUID authorId,
            String title,
            String contentType,
            PostStatsResp stats,
            String createdAt,
            Instant createdAtInstant) {

        PostSummaryResp toSummary(PostAuthorResp author, List<PostTagResp> tags, String coverUrl) {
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
            PostStatsResp stats,
            int ratingCount,
            BigDecimal ratingAvg,
            String createdAt) {}
}
