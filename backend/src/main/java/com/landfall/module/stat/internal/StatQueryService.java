package com.landfall.module.stat.internal;

import com.landfall.common.activity.ActivityLogQuery;
import com.landfall.common.activity.UserActivityCount;
import com.landfall.common.persistence.TransactionTemplates;
import com.landfall.module.auth.UserDirectory;
import com.landfall.module.auth.UserRegistrationMetrics;
import com.landfall.module.auth.UserSummary;
import com.landfall.module.post.PostStatMetrics;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 管理后台统计看板查询服务：统一按 {@code Asia/Shanghai} 左闭右开自然日窗口聚合总用户、今日新增注册、今日 DAU、
 * 近 7 日注册/活跃/新增有效公开作品趋势与活跃用户排行（经 {@link UserDirectory} 分批过滤已软删账号并补全昵称），
 * 并通过 {@link PostStatMetrics} 聚合已发布公开作品总量、热门标签分布、内容形态占比与高分作品榜。
 */
@Service
class StatQueryService {

    static final ZoneId STAT_ZONE = ZoneId.of("Asia/Shanghai");
    static final int TREND_DAYS = 7;
    static final int TOP_TAGS_LIMIT = 10;
    static final int TOP_RATED_POSTS_LIMIT = 8;
    static final int TOP_ACTIVE_USERS_LIMIT = 8;
    /** 活跃榜每批读取的候选用户数；候选流尽或凑满 Top 8 即停，不设固定候选上限。 */
    static final int TOP_ACTIVE_USERS_BATCH_SIZE = 32;
    /** UserDirectory 批量查询单批上限，避免一次 IN 查询携带过多 UUID。 */
    static final int USER_DIRECTORY_BATCH_SIZE = 50;

    static final List<String> CANONICAL_CONTENT_TYPES = List.of("TEXT", "IMAGE", "VIDEO");

    private final UserRegistrationMetrics userRegistrationMetrics;
    private final ActivityLogQuery activityLogQuery;
    private final PostStatMetrics postStatMetrics;
    private final UserDirectory userDirectory;
    private final Clock clock;
    private final TransactionTemplate readOnlyRepeatableReadTemplate;

    @Autowired
    StatQueryService(
            UserRegistrationMetrics userRegistrationMetrics,
            ActivityLogQuery activityLogQuery,
            PostStatMetrics postStatMetrics,
            UserDirectory userDirectory,
            TransactionTemplate transactionTemplate) {
        this(
                userRegistrationMetrics,
                activityLogQuery,
                postStatMetrics,
                userDirectory,
                Clock.system(STAT_ZONE),
                transactionTemplate);
    }

    StatQueryService(
            UserRegistrationMetrics userRegistrationMetrics,
            ActivityLogQuery activityLogQuery,
            PostStatMetrics postStatMetrics,
            UserDirectory userDirectory,
            Clock clock,
            TransactionTemplate transactionTemplate) {
        this.userRegistrationMetrics =
                Objects.requireNonNull(userRegistrationMetrics, "userRegistrationMetrics must not be null");
        this.activityLogQuery = Objects.requireNonNull(activityLogQuery, "activityLogQuery must not be null");
        this.postStatMetrics = Objects.requireNonNull(postStatMetrics, "postStatMetrics must not be null");
        this.userDirectory = Objects.requireNonNull(userDirectory, "userDirectory must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.readOnlyRepeatableReadTemplate = TransactionTemplates.readOnlyRepeatableRead(transactionTemplate);
    }

    /** 看板聚合入口：在只读 {@code REPEATABLE_READ} 快照事务内聚合，保证一次响应里的多条查询读到同一快照。 */
    StatOverviewResp overview() {
        return readOnlyRepeatableReadTemplate.execute(status -> buildOverview());
    }

    private StatOverviewResp buildOverview() {
        LocalDate today = LocalDate.now(clock.withZone(STAT_ZONE));
        LocalDate startDate = today.minusDays(TREND_DAYS - 1L);
        Instant fromInclusive = startDate.atStartOfDay(STAT_ZONE).toInstant();
        Instant toExclusive = today.plusDays(1L).atStartOfDay(STAT_ZONE).toInstant();

        long totalUsers = userRegistrationMetrics.countActiveUsers();
        Map<LocalDate, Long> dailyRegistrations =
                userRegistrationMetrics.countDailyRegistrations(fromInclusive, toExclusive, STAT_ZONE);
        Map<LocalDate, Long> dailyDau =
                countActiveDau(activityLogQuery.findDailyActiveUserIds(fromInclusive, toExclusive, STAT_ZONE));
        Map<LocalDate, Long> dailyPostCreations =
                postStatMetrics.countDailyPublishedPosts(fromInclusive, toExclusive, STAT_ZONE);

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

    /** 按自然日统计「当日有行为且查询时未软删」的去重用户数，软删判断完全经 {@link UserDirectory}。 */
    private Map<LocalDate, Long> countActiveDau(Map<LocalDate, List<UUID>> dailyCandidates) {
        Set<UUID> allCandidateIds = new LinkedHashSet<>();
        for (List<UUID> userIds : dailyCandidates.values()) {
            allCandidateIds.addAll(userIds);
        }
        if (allCandidateIds.isEmpty()) {
            return Map.of();
        }
        Set<UUID> activeIds = findActiveUserIds(allCandidateIds);
        Map<LocalDate, Long> counts = new HashMap<>();
        dailyCandidates.forEach((date, userIds) -> {
            long count = userIds.stream().filter(activeIds::contains).count();
            counts.put(date, count);
        });
        return Map.copyOf(counts);
    }

    private Set<UUID> findActiveUserIds(Collection<UUID> userIds) {
        List<UUID> ids = List.copyOf(userIds);
        Set<UUID> active = new HashSet<>();
        for (int start = 0; start < ids.size(); start += USER_DIRECTORY_BATCH_SIZE) {
            int end = Math.min(start + USER_DIRECTORY_BATCH_SIZE, ids.size());
            active.addAll(userDirectory.findAllByIds(ids.subList(start, end)).keySet());
        }
        return Set.copyOf(active);
    }

    private List<ActiveUserStatResp> activeUsers(Instant fromInclusive, Instant toExclusive) {
        List<ActiveUserStatResp> ranked = new ArrayList<>(TOP_ACTIVE_USERS_LIMIT);
        int offset = 0;
        while (ranked.size() < TOP_ACTIVE_USERS_LIMIT) {
            List<UserActivityCount> candidates = activityLogQuery.findTopActiveUsers(
                    fromInclusive, toExclusive, TOP_ACTIVE_USERS_BATCH_SIZE, offset);
            if (candidates.isEmpty()) {
                break;
            }
            Map<UUID, UserSummary> activeUsersById = userDirectory.findAllByIds(
                    candidates.stream().map(UserActivityCount::userId).toList());
            for (UserActivityCount candidate : candidates) {
                UserSummary active = activeUsersById.get(candidate.userId());
                if (active == null) {
                    continue;
                }
                ranked.add(new ActiveUserStatResp(candidate.userId(), active.nickname(), candidate.actionCount()));
                if (ranked.size() == TOP_ACTIVE_USERS_LIMIT) {
                    return List.copyOf(ranked);
                }
            }
            if (candidates.size() < TOP_ACTIVE_USERS_BATCH_SIZE) {
                break;
            }
            offset += candidates.size();
        }
        return List.copyOf(ranked);
    }
}
