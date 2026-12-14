package com.landfall.common.activity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ActivityLogQueryTest {

    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");

    private final ActivityLogMapper activityLogMapper = mock(ActivityLogMapper.class);
    private final ActivityLogQuery query = new ActivityLogQuery(activityLogMapper);

    @Test
    void countDailyPostCreations_passesUtcWindowAndZoneIdAndReturnsImmutableMap() {
        Instant from = Instant.parse("2026-11-30T16:00:00Z");
        Instant to = Instant.parse("2026-12-01T16:00:00Z");
        when(activityLogMapper.selectDailyPostCreations(any(), any(), any()))
                .thenReturn(List.of(new ActivityLogMapper.DailyCountRow(LocalDate.of(2026, 12, 1), 3L)));

        Map<LocalDate, Long> actual = query.countDailyPostCreations(from, to, SHANGHAI);

        assertEquals(Map.of(LocalDate.of(2026, 12, 1), 3L), actual);
        verify(activityLogMapper)
                .selectDailyPostCreations(from.atOffset(ZoneOffset.UTC), to.atOffset(ZoneOffset.UTC), "Asia/Shanghai");
        assertThrows(UnsupportedOperationException.class, () -> actual.put(LocalDate.of(2026, 12, 2), 1L));
    }

    @Test
    void countDailyPostCreations_rejectsNullArgumentsAndNonAscendingWindow() {
        Instant from = Instant.parse("2026-11-30T16:00:00Z");
        Instant to = Instant.parse("2026-12-01T16:00:00Z");
        assertThrows(NullPointerException.class, () -> query.countDailyPostCreations(null, to, SHANGHAI));
        assertThrows(NullPointerException.class, () -> query.countDailyPostCreations(from, null, SHANGHAI));
        assertThrows(NullPointerException.class, () -> query.countDailyPostCreations(from, to, null));
        assertThrows(IllegalArgumentException.class, () -> query.countDailyPostCreations(to, to, SHANGHAI));
        assertThrows(IllegalArgumentException.class, () -> query.countDailyPostCreations(to, from, SHANGHAI));
    }

    @Test
    void findTopActiveUsers_mapsRowsInMapperOrderAndReturnsImmutableList() {
        Instant from = Instant.parse("2026-11-30T16:00:00Z");
        Instant to = Instant.parse("2026-12-08T16:00:00Z");
        UUID first = UUID.fromString("01960000-0000-7000-8000-000000000001");
        UUID second = UUID.fromString("01960000-0000-7000-8000-000000000002");
        when(activityLogMapper.selectTopActiveUsers(any(), any(), anyInt()))
                .thenReturn(List.of(
                        new ActivityLogMapper.TopActiveUserRow(first, 9L),
                        new ActivityLogMapper.TopActiveUserRow(second, 4L)));

        List<UserActivityCount> actual = query.findTopActiveUsers(from, to, 2);

        assertEquals(List.of(new UserActivityCount(first, 9L), new UserActivityCount(second, 4L)), actual);
        verify(activityLogMapper).selectTopActiveUsers(from.atOffset(ZoneOffset.UTC), to.atOffset(ZoneOffset.UTC), 2);
        assertThrows(UnsupportedOperationException.class, () -> actual.add(new UserActivityCount(second, 4L)));
    }

    @Test
    void findTopActiveUsers_rejectsNullArgumentsNonAscendingWindowAndNonPositiveLimit() {
        Instant from = Instant.parse("2026-11-30T16:00:00Z");
        Instant to = Instant.parse("2026-12-08T16:00:00Z");
        assertThrows(NullPointerException.class, () -> query.findTopActiveUsers(null, to, 2));
        assertThrows(NullPointerException.class, () -> query.findTopActiveUsers(from, null, 2));
        assertThrows(IllegalArgumentException.class, () -> query.findTopActiveUsers(to, to, 2));
        assertThrows(IllegalArgumentException.class, () -> query.findTopActiveUsers(to, from, 2));
        assertThrows(IllegalArgumentException.class, () -> query.findTopActiveUsers(from, to, 0));
        assertThrows(IllegalArgumentException.class, () -> query.findTopActiveUsers(from, to, -1));
    }
}
