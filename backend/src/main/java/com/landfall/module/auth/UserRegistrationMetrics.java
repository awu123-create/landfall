package com.landfall.module.auth;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Map;
import java.util.Objects;
import java.util.function.LongSupplier;

/**
 * 供统计模块读取未软删用户总数与按自然日汇总的新增注册数，避免跨模块直接访问 {@code sys_user} 表或 auth 内部实现。
 */
public class UserRegistrationMetrics {

    @FunctionalInterface
    public interface DailyRegistrationLookup {
        Map<LocalDate, Long> countDaily(Instant fromInclusive, Instant toExclusive, ZoneId zone);
    }

    private final LongSupplier activeUserCounter;
    private final DailyRegistrationLookup dailyRegistrationLookup;

    public UserRegistrationMetrics(LongSupplier activeUserCounter, DailyRegistrationLookup dailyRegistrationLookup) {
        this.activeUserCounter = Objects.requireNonNull(activeUserCounter, "activeUserCounter must not be null");
        this.dailyRegistrationLookup =
                Objects.requireNonNull(dailyRegistrationLookup, "dailyRegistrationLookup must not be null");
    }

    public long countActiveUsers() {
        return activeUserCounter.getAsLong();
    }

    public Map<LocalDate, Long> countDailyRegistrations(Instant fromInclusive, Instant toExclusive, ZoneId zone) {
        Objects.requireNonNull(fromInclusive, "fromInclusive must not be null");
        Objects.requireNonNull(toExclusive, "toExclusive must not be null");
        Objects.requireNonNull(zone, "zone must not be null");
        if (!fromInclusive.isBefore(toExclusive)) {
            throw new IllegalArgumentException("fromInclusive must be before toExclusive");
        }
        return Map.copyOf(dailyRegistrationLookup.countDaily(fromInclusive, toExclusive, zone));
    }
}
