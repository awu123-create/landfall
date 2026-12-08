package com.landfall.module.stat.internal;

import com.landfall.common.activity.ActivityLogQuery;
import com.landfall.module.auth.UserRegistrationMetrics;
import com.landfall.module.post.PostStatMetrics;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * 管理后台统计看板查询服务：统一按 {@code Asia/Shanghai} 左闭右开自然日窗口聚合总用户、今日新增注册、今日 DAU、近 7 日趋势，
 * 并通过 {@link PostStatMetrics} 聚合已发布作品总量、热门标签分布、内容形态占比与高分作品榜。
 */
@Service
class StatQueryService {

    static final ZoneId STAT_ZONE = ZoneId.of("Asia/Shanghai");
    static final int TREND_DAYS = 7;
    static final int TOP_TAGS_LIMIT = 10;
    static final int TOP_RATED_POSTS_LIMIT = 8;
    static final List<String> CANONICAL_CONTENT_TYPES = List.of("TEXT", "IMAGE", "VIDEO");

    private final UserRegistrationMetrics userRegistrationMetrics;
    private final ActivityLogQuery activityLogQuery;
    private final PostStatMetrics postStatMetrics;
    private final Clock clock;

    @Autowired
    StatQueryService(
            UserRegistrationMetrics userRegistrationMetrics,
            ActivityLogQuery activityLogQuery,
            PostStatMetrics postStatMetrics) {
        this(userRegistrationMetrics, activityLogQuery, postStatMetrics, Clock.system(STAT_ZONE));
    }

    StatQueryService(
            UserRegistrationMetrics userRegistrationMetrics,
            ActivityLogQuery activityLogQuery,
            PostStatMetrics postStatMetrics,
            Clock clock) {
        this.userRegistrationMetrics =
                Objects.requireNonNull(userRegistrationMetrics, "userRegistrationMetrics must not be null");
        this.activityLogQuery = Objects.requireNonNull(activityLogQuery, "activityLogQuery must not be null");
        this.postStatMetrics = Objects.requireNonNull(postStatMetrics, "postStatMetrics must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    StatOverviewResp overview() {
        LocalDate today = LocalDate.now(clock.withZone(STAT_ZONE));
        LocalDate startDate = today.minusDays(TREND_DAYS - 1L);
        Instant fromInclusive = startDate.atStartOfDay(STAT_ZONE).toInstant();
        Instant toExclusive = today.plusDays(1L).atStartOfDay(STAT_ZONE).toInstant();

        long totalUsers = userRegistrationMetrics.countActiveUsers();
        Map<LocalDate, Long> dailyRegistrations =
                userRegistrationMetrics.countDailyRegistrations(fromInclusive, toExclusive, STAT_ZONE);
        Map<LocalDate, Long> dailyDau = activityLogQuery.countDailyActiveUsers(fromInclusive, toExclusive, STAT_ZONE);

        List<DailyStatResp> dailyTrends = new ArrayList<>(TREND_DAYS);
        for (int i = 0; i < TREND_DAYS; i++) {
            LocalDate date = startDate.plusDays(i);
            dailyTrends.add(new DailyStatResp(
                    date, dailyRegistrations.getOrDefault(date, 0L), dailyDau.getOrDefault(date, 0L)));
        }

        long totalPosts = postStatMetrics.countPublishedPosts();
        List<TagStatResp> topTags = postStatMetrics.topTags(TOP_TAGS_LIMIT).stream()
                .map(tag -> new TagStatResp(tag.tagId(), tag.tagName(), tag.postCount()))
                .toList();

        Map<String, Long> rawDistribution = postStatMetrics.countPublishedByContentType();
        List<ContentTypeStatResp> contentTypeDistribution = CANONICAL_CONTENT_TYPES.stream()
                .map(type -> new ContentTypeStatResp(type, rawDistribution.getOrDefault(type, 0L)))
                .toList();

        List<TopRatedPostStatResp> topRatedPosts = postStatMetrics.topRatedPosts(TOP_RATED_POSTS_LIMIT).stream()
                .map(post -> new TopRatedPostStatResp(
                        post.postId(),
                        post.title(),
                        post.authorNickname(),
                        post.contentType(),
                        post.ratingAvg(),
                        post.ratingCount(),
                        post.likeCount()))
                .toList();

        return new StatOverviewResp(
                totalUsers,
                dailyRegistrations.getOrDefault(today, 0L),
                dailyDau.getOrDefault(today, 0L),
                today,
                dailyTrends,
                totalPosts,
                topTags,
                contentTypeDistribution,
                topRatedPosts);
    }
}
