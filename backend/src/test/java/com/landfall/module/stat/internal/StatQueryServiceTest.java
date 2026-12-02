package com.landfall.module.stat.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.landfall.common.activity.ActivityLogQuery;
import com.landfall.module.auth.UserRegistrationMetrics;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class StatQueryServiceTest {

    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");

    @Test
    void overview_usesAsiaShanghaiWindowZeroFillsSevenDaysAndMatchesTodayKpis() {
        // 2026-12-01T16:30:00Z 对应 Asia/Shanghai 2026-12-02 00:30:00，验证不误按 UTC 归日。
        Clock fixedClock = Clock.fixed(Instant.parse("2026-12-01T16:30:00Z"), ZoneId.of("UTC"));
        Instant expectedFrom = LocalDate.of(2026, 11, 26).atStartOfDay(SHANGHAI).toInstant();
        Instant expectedTo = LocalDate.of(2026, 12, 3).atStartOfDay(SHANGHAI).toInstant();

        AtomicReference<Instant> capturedFrom = new AtomicReference<>();
        AtomicReference<Instant> capturedTo = new AtomicReference<>();
        AtomicReference<ZoneId> capturedZone = new AtomicReference<>();
        UserRegistrationMetrics registrationMetrics = new UserRegistrationMetrics(() -> 42L, (from, to, zone) -> {
            capturedFrom.set(from);
            capturedTo.set(to);
            capturedZone.set(zone);
            return Map.of(
                    LocalDate.of(2026, 11, 26), 3L,
                    LocalDate.of(2026, 12, 2), 5L);
        });

        ActivityLogQuery activityLogQuery = mock(ActivityLogQuery.class);
        when(activityLogQuery.countDailyActiveUsers(any(), any(), any()))
                .thenReturn(Map.of(
                        LocalDate.of(2026, 11, 28), 7L,
                        LocalDate.of(2026, 12, 2), 11L));

        StatQueryService service = new StatQueryService(registrationMetrics, activityLogQuery, fixedClock);
        StatOverviewResp overview = service.overview();

        assertEquals(expectedFrom, capturedFrom.get());
        assertEquals(expectedTo, capturedTo.get());
        assertEquals(SHANGHAI, capturedZone.get());
        verify(activityLogQuery).countDailyActiveUsers(expectedFrom, expectedTo, SHANGHAI);

        assertEquals(42L, overview.totalUsers());
        assertEquals(5L, overview.todayNewUsers());
        assertEquals(11L, overview.todayDau());
        assertEquals(LocalDate.of(2026, 12, 2), overview.asOfDate());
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
    }

    @Test
    void overview_emptyData_returnsZerosAndSevenZeroFilledDays() {
        Clock fixedClock = Clock.fixed(Instant.parse("2026-12-02T04:00:00Z"), SHANGHAI);
        UserRegistrationMetrics registrationMetrics =
                new UserRegistrationMetrics(() -> 0L, (from, to, zone) -> Map.of());
        ActivityLogQuery activityLogQuery = mock(ActivityLogQuery.class);
        when(activityLogQuery.countDailyActiveUsers(any(), any(), any())).thenReturn(Map.of());

        StatOverviewResp overview = new StatQueryService(registrationMetrics, activityLogQuery, fixedClock).overview();

        assertEquals(0L, overview.totalUsers());
        assertEquals(0L, overview.todayNewUsers());
        assertEquals(0L, overview.todayDau());
        assertEquals(LocalDate.of(2026, 12, 2), overview.asOfDate());
        assertEquals(7, overview.dailyTrends().size());
        assertEquals(
                LocalDate.of(2026, 11, 26), overview.dailyTrends().getFirst().date());
        assertEquals(LocalDate.of(2026, 12, 2), overview.dailyTrends().getLast().date());
        overview.dailyTrends().forEach(point -> {
            assertEquals(0L, point.newUsers());
            assertEquals(0L, point.dau());
        });
    }

    @Test
    void registrationMetrics_rejectsEmptyOrInvertedWindow() {
        UserRegistrationMetrics metrics = new UserRegistrationMetrics(() -> 0L, (from, to, zone) -> Map.of());
        Instant t = Instant.parse("2026-12-02T00:00:00Z");

        assertThrows(IllegalArgumentException.class, () -> metrics.countDailyRegistrations(t, t, SHANGHAI));
        assertThrows(
                IllegalArgumentException.class, () -> metrics.countDailyRegistrations(t.plusSeconds(1), t, SHANGHAI));
    }
}
