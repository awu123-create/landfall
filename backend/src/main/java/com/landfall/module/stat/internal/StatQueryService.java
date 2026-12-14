package com.landfall.module.stat.internal;

import com.landfall.common.activity.ActivityLogQuery;
import com.landfall.common.activity.UserActivityCount;
import com.landfall.module.auth.UserDirectory;
import com.landfall.module.auth.UserRegistrationMetrics;
import com.landfall.module.auth.UserSummary;
import com.landfall.module.post.PostStatMetrics;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * 管理后台统计看板查询服务：统一按 {@code Asia/Shanghai} 左闭右开自然日窗口聚合总用户、今日新增注册、今日 DAU、
 * 近 7 日注册/活跃/发帖趋势与活跃用户排行（经 {@link UserDirectory} 一次批量补全昵称并过滤已软删账号），
 * 并通过 {@link PostStatMetrics} 聚合已发布作品总量、热门标签分布、内容形态占比与高分作品榜。
 */
@Service
class StatQueryService {

    static final ZoneId STAT_ZONE = ZoneId.of("Asia/Shanghai");
    static final int TREND_DAYS = 7;
    static final int TOP_TAGS_LIMIT = 10;
    static final int TOP_RATED_POSTS_LIMIT = 8;
    static final int TOP_ACTIVE_USERS_LIMIT = 8;
    /** 多取候选再过滤已软删账号，避免已删用户的历史流水挤占有效用户的榜单名额。 */
    static final int TOP_ACTIVE_USERS_CANDIDATE_LIMIT = 64;

    static final List<String> CANONICAL_CONTENT_TYPES = List.of("TEXT", "IMAGE", "VIDEO");

    private final UserRegistrationMetrics userRegistrationMetrics;
    private final ActivityLogQuery activityLogQuery;
    private final PostStatMetrics postStatMetrics;
    private final UserDirectory userDirectory;
    private final Clock clock;

    @Autowired
    StatQueryService(
            UserRegistrationMetrics userRegistrationMetrics,
            ActivityLogQuery activityLogQuery,
            PostStatMetrics postStatMetrics,
            UserDirectory userDirectory) {
        this(userRegistrationMetrics, activityLogQuery, postStatMetrics, userDirectory, Clock.system(STAT_ZONE));
    }

    StatQueryService(
            UserRegistrationMetrics userRegistrationMetrics,
            ActivityLogQuery activityLogQuery,
            PostStatMetrics postStatMetrics,
            UserDirectory userDirectory,
            Clock clock) {
        this.userRegistrationMetrics =
                Objects.requireNonNull(userRegistrationMetrics, "userRegistrationMetrics must not be null");
        this.activityLogQuery = Objects.requireNonNull(activityLogQuery, "activityLogQuery must not be null");
        this.postStatMetrics = Objects.requireNonNull(postStatMetrics, "postStatMetrics must not be null");
        this.userDirectory = Objects.requireNonNull(userDirectory, "userDirectory must not be null");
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
        Map<LocalDate, Long> dailyPostCreations =
                activityLogQuery.countDailyPostCreations(fromInclusive, toExclusive, STAT_ZONE);

        List<DailyStatResp> dailyTrends = new ArrayList<>(TREND_DAYS);
        for (int i = 0; i < TREND_DAYS; i++) {
            LocalDate date = startDate.plusDays(i);
            dailyTrends.add(new DailyStatResp(
                    date,
                    dailyRegistrations.getOrDefault(date, 0L),
                    dailyDau.getOrDefault(date, 0L),
                    dailyPostCreations.getOrDefault(date, 0L)));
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

        List<ActiveUserStatResp> activeUsers = activeUsers(fromInclusive, toExclusive);

        return new StatOverviewResp(
                totalUsers,
                dailyRegistrations.getOrDefault(today, 0L),
                dailyDau.getOrDefault(today, 0L),
                today,
                dailyTrends,
                totalPosts,
                topTags,
                contentTypeDistribution,
                topRatedPosts,
                activeUsers);
    }

    private List<ActiveUserStatResp> activeUsers(Instant fromInclusive, Instant toExclusive) {
        List<UserActivityCount> candidates =
                activityLogQuery.findTopActiveUsers(fromInclusive, toExclusive, TOP_ACTIVE_USERS_CANDIDATE_LIMIT);
        if (candidates.isEmpty()) {
            return List.of();
        }
        List<UUID> candidateIds =
                candidates.stream().map(UserActivityCount::userId).toList();
        Map<UUID, UserSummary> activeUsersById = userDirectory.findAllByIds(candidateIds);
        return candidates.stream()
                .filter(candidate -> activeUsersById.containsKey(candidate.userId()))
                .limit(TOP_ACTIVE_USERS_LIMIT)
                .map(candidate -> new ActiveUserStatResp(
                        candidate.userId(),
                        activeUsersById.get(candidate.userId()).nickname(),
                        candidate.actionCount()))
                .toList();
    }
}
