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
}
