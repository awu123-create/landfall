package com.landfall.common.activity;

import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Instant;
import java.time.ZoneId;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ActivityLogQueryTest {

    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");

    @Test
    void countDailyActiveUsers_rejectsEmptyOrInvertedWindow() {
        ActivityLogQuery query = new ActivityLogQuery(null);
        Instant t = Instant.parse("2026-12-02T00:00:00Z");

        assertThrows(IllegalArgumentException.class, () -> query.countDailyActiveUsers(t, t, SHANGHAI));
        assertThrows(IllegalArgumentException.class, () -> query.countDailyActiveUsers(t.plusSeconds(1), t, SHANGHAI));
    }

    @Test
    void findRecentPostActivities_rejectsNonPositiveLimit() {
        ActivityLogQuery query = new ActivityLogQuery(null);
        UUID userId = UUID.fromString("01960000-0000-7000-8000-000000000001");
        Instant since = Instant.parse("2026-11-08T00:00:00Z");

        assertThrows(IllegalArgumentException.class, () -> query.findRecentPostActivities(userId, since, 0));
        assertThrows(IllegalArgumentException.class, () -> query.findRecentPostActivities(userId, since, -5));
    }
}
