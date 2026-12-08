package com.landfall.common.activity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ActivityLogQueryTest {

    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");

    @Test
    void countDailyActiveUsers_passesUtcOffsetsAndZoneIdAndMapsRows() {
        ActivityLogMapper mapper = mock(ActivityLogMapper.class);
        Instant from = Instant.parse("2026-11-25T16:00:00Z");
        Instant to = Instant.parse("2026-12-02T16:00:00Z");
        OffsetDateTime expectedFrom = from.atOffset(ZoneOffset.UTC);
        OffsetDateTime expectedTo = to.atOffset(ZoneOffset.UTC);
        when(mapper.selectDailyActiveUsers(expectedFrom, expectedTo, "Asia/Shanghai"))
                .thenReturn(List.of(
                        new ActivityLogMapper.DailyCountRow(LocalDate.of(2026, 11, 26), 4L),
                        new ActivityLogMapper.DailyCountRow(LocalDate.of(2026, 12, 2), 9L)));

        ActivityLogQuery query = new ActivityLogQuery(mapper);
        Map<LocalDate, Long> result = query.countDailyActiveUsers(from, to, SHANGHAI);

        verify(mapper).selectDailyActiveUsers(expectedFrom, expectedTo, "Asia/Shanghai");
        assertEquals(Map.of(LocalDate.of(2026, 11, 26), 4L, LocalDate.of(2026, 12, 2), 9L), result);
    }

    @Test
    void countDailyActiveUsers_rejectsEmptyOrInvertedWindow() {
        ActivityLogQuery query = new ActivityLogQuery(mock(ActivityLogMapper.class));
        Instant t = Instant.parse("2026-12-02T00:00:00Z");

        assertThrows(IllegalArgumentException.class, () -> query.countDailyActiveUsers(t, t, SHANGHAI));
        assertThrows(IllegalArgumentException.class, () -> query.countDailyActiveUsers(t.plusSeconds(1), t, SHANGHAI));
    }

    @Test
    void findRecentPostActivities_passesUtcOffsetAndMapsInstant() {
        ActivityLogMapper mapper = mock(ActivityLogMapper.class);
        UUID userId = UUID.fromString("01960000-0000-7000-8000-000000000001");
        UUID postId = UUID.fromString("01960000-0000-7000-8000-000000000002");
        Instant since = Instant.parse("2026-11-08T00:00:00Z");
        Instant created = Instant.parse("2026-12-07T12:30:00Z");
        when(mapper.selectRecentPostActivities(userId, since.atOffset(ZoneOffset.UTC), 50))
                .thenReturn(List.of(new ActivityLogMapper.PostActivityRow(
                        postId, ActivityAction.POST_COLLECT, created.atOffset(ZoneOffset.UTC))));

        ActivityLogQuery query = new ActivityLogQuery(mapper);
        List<UserPostActivity> activities = query.findRecentPostActivities(userId, since, 50);

        verify(mapper).selectRecentPostActivities(userId, since.atOffset(ZoneOffset.UTC), 50);
        assertEquals(List.of(new UserPostActivity(postId, ActivityAction.POST_COLLECT, created)), activities);
    }

    @Test
    void findRecentPostActivities_rejectsNonPositiveLimit() {
        ActivityLogQuery query = new ActivityLogQuery(mock(ActivityLogMapper.class));
        UUID userId = UUID.fromString("01960000-0000-7000-8000-000000000001");
        Instant since = Instant.parse("2026-11-08T00:00:00Z");

        assertThrows(IllegalArgumentException.class, () -> query.findRecentPostActivities(userId, since, 0));
        assertThrows(IllegalArgumentException.class, () -> query.findRecentPostActivities(userId, since, -5));
    }
}
