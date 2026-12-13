package com.landfall.module.stat.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.landfall.common.activity.ActivityLogQuery;
import com.landfall.module.auth.UserRegistrationMetrics;
import com.landfall.module.post.PostStatMetrics;
import com.landfall.module.post.TagPostCount;
import com.landfall.module.post.TopRatedPostMetric;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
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

        UUID tagId = UUID.fromString("01960000-0000-7000-8000-000000000001");
        UUID postId = UUID.fromString("01960000-0000-7000-8000-000000000002");
        PostStatMetrics postStatMetrics = new PostStatMetrics(
                () -> 15L,
                ignored -> List.of(new TagPostCount(tagId, "摄影", 9L)),
                () -> Map.of("TEXT", 6L, "IMAGE", 9L),
                ignored -> List.of(
                        new TopRatedPostMetric(postId, "星夜灯塔", "观星者", "IMAGE", new BigDecimal("4.85"), 12, 30)));

        StatOverviewResp overview =
                new StatQueryService(registrationMetrics, activityLogQuery, postStatMetrics, fixedClock).overview();

        assertEquals(42L, overview.totalUsers());
        assertEquals(5L, overview.todayNewUsers());
        assertEquals(11L, overview.todayDau());
        // 统计基准日按 Asia/Shanghai 归日为 2026-12-02，而非 UTC 的 2026-12-01。
        assertEquals(LocalDate.of(2026, 12, 2), overview.asOfDate());
        // 7 日窗口精确覆盖 11-26..12-02，缺失日补 0。
        assertEquals(
                List.of(
                        new DailyStatResp(LocalDate.of(2026, 11, 26), 3L, 0L),
                        new DailyStatResp(LocalDate.of(2026, 11, 27), 0L, 0L),
                        new DailyStatResp(LocalDate.of(2026, 11, 28), 0L, 7L),
                        new DailyStatResp(LocalDate.of(2026, 11, 29), 0L, 0L),
                        new DailyStatResp(LocalDate.of(2026, 11, 30), 0L, 0L),
                        new DailyStatResp(LocalDate.of(2026, 12, 1), 0L, 0L),
                        new DailyStatResp(LocalDate.of(2026, 12, 2), 5L, 11L)),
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
    }

    @Test
    void overview_emptyData_returnsZerosZeroFilledDaysAndCanonicalZeroContentTypes() {
        Clock fixedClock = Clock.fixed(Instant.parse("2026-12-02T04:00:00Z"), SHANGHAI);
        UserRegistrationMetrics registrationMetrics =
                new UserRegistrationMetrics(() -> 0L, (from, to, zone) -> Map.of());
        ActivityLogQuery activityLogQuery = mock(ActivityLogQuery.class);
        when(activityLogQuery.countDailyActiveUsers(any(), any(), any())).thenReturn(Map.of());
        PostStatMetrics postStatMetrics =
                new PostStatMetrics(() -> 0L, ignored -> List.of(), Map::of, ignored -> List.of());

        StatOverviewResp overview =
                new StatQueryService(registrationMetrics, activityLogQuery, postStatMetrics, fixedClock).overview();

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
        });
        assertEquals(List.of(), overview.topTags());
        assertEquals(
                List.of(
                        new ContentTypeStatResp("TEXT", 0L),
                        new ContentTypeStatResp("IMAGE", 0L),
                        new ContentTypeStatResp("VIDEO", 0L)),
                overview.contentTypeDistribution());
        assertEquals(List.of(), overview.topRatedPosts());
    }
}
