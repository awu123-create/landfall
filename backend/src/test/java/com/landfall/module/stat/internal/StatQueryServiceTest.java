package com.landfall.module.stat.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.landfall.common.activity.ActivityLogQuery;
import com.landfall.common.activity.UserActivityCount;
import com.landfall.module.auth.UserDirectory;
import com.landfall.module.auth.UserRegistrationMetrics;
import com.landfall.module.auth.UserSummary;
import com.landfall.module.post.PostStatMetrics;
import com.landfall.module.post.TagPostCount;
import com.landfall.module.post.TopRatedPostMetric;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class StatQueryServiceTest {

    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");

    @Test
    void overview_usesAsiaShanghaiWindowZeroFillsSevenDaysAndIncludesPhaseTwoContentMetrics() {
        // 2026-12-01T16:30:00Z 对应 Asia/Shanghai 2026-12-02 00:30:00，验证不误按 UTC 归日。
        Clock fixedClock = Clock.fixed(Instant.parse("2026-12-01T16:30:00Z"), ZoneId.of("UTC"));

        UserRegistrationMetrics registrationMetrics = new UserRegistrationMetrics(
                () -> 42L,
                (from, to, zone) -> Map.of(
                        LocalDate.of(2026, 11, 26), 3L,
                        LocalDate.of(2026, 12, 2), 5L));

        ActivityLogQuery activityLogQuery = mock(ActivityLogQuery.class);
        when(activityLogQuery.countDailyActiveUsers(any(), any(), any()))
                .thenReturn(Map.of(
                        LocalDate.of(2026, 11, 28), 7L,
                        LocalDate.of(2026, 12, 2), 11L));
        when(activityLogQuery.countDailyPostCreations(any(), any(), any()))
                .thenReturn(Map.of(
                        LocalDate.of(2026, 11, 26), 2L,
                        LocalDate.of(2026, 12, 2), 4L));
        when(activityLogQuery.findTopActiveUsers(any(), any(), anyInt())).thenReturn(List.of());

        UUID tagId = UUID.fromString("01960000-0000-7000-8000-000000000001");
        UUID postId = UUID.fromString("01960000-0000-7000-8000-000000000002");
        PostStatMetrics postStatMetrics = new PostStatMetrics(
                () -> 15L,
                ignored -> List.of(new TagPostCount(tagId, "摄影", 9L)),
                () -> Map.of("TEXT", 6L, "IMAGE", 9L),
                ignored -> List.of(
                        new TopRatedPostMetric(postId, "星夜灯塔", "观星者", "IMAGE", new BigDecimal("4.85"), 12, 30)));

        StatOverviewResp overview = new StatQueryService(
                        registrationMetrics,
                        activityLogQuery,
                        postStatMetrics,
                        new UserDirectory(ids -> Map.of()),
                        fixedClock)
                .overview();

        assertEquals(42L, overview.totalUsers());
        assertEquals(5L, overview.todayNewUsers());
        assertEquals(11L, overview.todayDau());
        // 统计基准日按 Asia/Shanghai 归日为 2026-12-02，而非 UTC 的 2026-12-01。
        assertEquals(LocalDate.of(2026, 12, 2), overview.asOfDate());
        // 7 日窗口精确覆盖 11-26..12-02，缺失日补 0。
        assertEquals(
                List.of(
                        new DailyStatResp(LocalDate.of(2026, 11, 26), 3L, 0L, 2L),
                        new DailyStatResp(LocalDate.of(2026, 11, 27), 0L, 0L, 0L),
                        new DailyStatResp(LocalDate.of(2026, 11, 28), 0L, 7L, 0L),
                        new DailyStatResp(LocalDate.of(2026, 11, 29), 0L, 0L, 0L),
                        new DailyStatResp(LocalDate.of(2026, 11, 30), 0L, 0L, 0L),
                        new DailyStatResp(LocalDate.of(2026, 12, 1), 0L, 0L, 0L),
                        new DailyStatResp(LocalDate.of(2026, 12, 2), 5L, 11L, 4L)),
                overview.dailyTrends());

        assertEquals(15L, overview.totalPosts());
        assertEquals(List.of(new TagStatResp(tagId, "摄影", 9L)), overview.topTags());
        assertEquals(
                List.of(
                        new ContentTypeStatResp("TEXT", 6L),
                        new ContentTypeStatResp("IMAGE", 9L),
                        new ContentTypeStatResp("VIDEO", 0L)),
                overview.contentTypeDistribution());
        assertEquals(
                List.of(new TopRatedPostStatResp(postId, "星夜灯塔", "观星者", "IMAGE", new BigDecimal("4.85"), 12, 30)),
                overview.topRatedPosts());
        assertEquals(List.of(), overview.activeUsers());
    }

    @Test
    void overview_activeUsers_batchResolvesNicknamesOnceFiltersSoftDeletedAndCapsAtEight() {
        Clock fixedClock = Clock.fixed(Instant.parse("2026-12-02T04:00:00Z"), SHANGHAI);
        UserRegistrationMetrics registrationMetrics =
                new UserRegistrationMetrics(() -> 0L, (from, to, zone) -> Map.of());
        PostStatMetrics postStatMetrics =
                new PostStatMetrics(() -> 0L, ignored -> List.of(), Map::of, ignored -> List.of());

        // 11 名候选：前 2 名（排名最高）已软删，不在 UserDirectory 中；其后 9 名有效，Top 8 必须截断第 9 名。
        List<UserActivityCount> candidates = new ArrayList<>();
        Map<UUID, UserSummary> directory = new HashMap<>();
        List<UUID> expectedActiveOrder = new ArrayList<>();
        for (int i = 0; i < 11; i++) {
            UUID userId = UUID.fromString(String.format("01960000-0000-7000-8000-%012d", i + 1));
            candidates.add(new UserActivityCount(userId, 100L - i));
            if (i >= 2) {
                directory.put(userId, new UserSummary(userId, "用户" + i, null, ""));
                expectedActiveOrder.add(userId);
            }
        }

        ActivityLogQuery activityLogQuery = mock(ActivityLogQuery.class);
        when(activityLogQuery.countDailyActiveUsers(any(), any(), any())).thenReturn(Map.of());
        when(activityLogQuery.countDailyPostCreations(any(), any(), any())).thenReturn(Map.of());
        when(activityLogQuery.findTopActiveUsers(any(), any(), anyInt())).thenReturn(candidates);

        AtomicInteger lookupCalls = new AtomicInteger();
        UserDirectory userDirectory = new UserDirectory((Collection<UUID> ids) -> {
            lookupCalls.incrementAndGet();
            Map<UUID, UserSummary> found = new HashMap<>();
            for (UUID id : ids) {
                if (directory.containsKey(id)) {
                    found.put(id, directory.get(id));
                }
            }
            return found;
        });

        StatOverviewResp overview = new StatQueryService(
                        registrationMetrics, activityLogQuery, postStatMetrics, userDirectory, fixedClock)
                .overview();

        assertEquals(1, lookupCalls.get(), "昵称必须经 UserDirectory 一次批量查出，不允许逐个循环单查");
        assertEquals(
                StatQueryService.TOP_ACTIVE_USERS_LIMIT, overview.activeUsers().size());
        List<ActiveUserStatResp> expected = new ArrayList<>();
        for (int i = 2; i < 10; i++) {
            expected.add(new ActiveUserStatResp(expectedActiveOrder.get(i - 2), "用户" + i, 100L - i));
        }
        assertEquals(expected, overview.activeUsers());
    }

    @Test
    void overview_emptyData_returnsZerosZeroFilledDaysAndCanonicalZeroContentTypes() {
        Clock fixedClock = Clock.fixed(Instant.parse("2026-12-02T04:00:00Z"), SHANGHAI);
        UserRegistrationMetrics registrationMetrics =
                new UserRegistrationMetrics(() -> 0L, (from, to, zone) -> Map.of());
        ActivityLogQuery activityLogQuery = mock(ActivityLogQuery.class);
        when(activityLogQuery.countDailyActiveUsers(any(), any(), any())).thenReturn(Map.of());
        when(activityLogQuery.countDailyPostCreations(any(), any(), any())).thenReturn(Map.of());
        when(activityLogQuery.findTopActiveUsers(any(), any(), anyInt())).thenReturn(List.of());
        PostStatMetrics postStatMetrics =
                new PostStatMetrics(() -> 0L, ignored -> List.of(), Map::of, ignored -> List.of());
        AtomicInteger lookupCalls = new AtomicInteger();
        UserDirectory userDirectory = new UserDirectory(ids -> {
            lookupCalls.incrementAndGet();
            return Map.of();
        });

        StatOverviewResp overview = new StatQueryService(
                        registrationMetrics, activityLogQuery, postStatMetrics, userDirectory, fixedClock)
                .overview();

        assertEquals(0L, overview.totalUsers());
        assertEquals(0L, overview.todayNewUsers());
        assertEquals(0L, overview.todayDau());
        assertEquals(0L, overview.totalPosts());
        assertEquals(LocalDate.of(2026, 12, 2), overview.asOfDate());
        assertEquals(7, overview.dailyTrends().size());
        assertEquals(
                LocalDate.of(2026, 11, 26), overview.dailyTrends().getFirst().date());
        assertEquals(LocalDate.of(2026, 12, 2), overview.dailyTrends().getLast().date());
        overview.dailyTrends().forEach(point -> {
            assertEquals(0L, point.newUsers());
            assertEquals(0L, point.dau());
            assertEquals(0L, point.postCount());
        });
        assertEquals(List.of(), overview.topTags());
        assertEquals(
                List.of(
                        new ContentTypeStatResp("TEXT", 0L),
                        new ContentTypeStatResp("IMAGE", 0L),
                        new ContentTypeStatResp("VIDEO", 0L)),
                overview.contentTypeDistribution());
        assertEquals(List.of(), overview.topRatedPosts());
        assertEquals(List.of(), overview.activeUsers());
        assertEquals(0, lookupCalls.get(), "无候选活跃用户时不应触发 UserDirectory 查询");
    }
}
