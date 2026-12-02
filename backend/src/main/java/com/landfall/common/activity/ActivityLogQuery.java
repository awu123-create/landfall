package com.landfall.common.activity;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

/**
 * 跨模块活跃行为流水聚合查询器，按调用方指定时区汇总每日去重活跃用户数（DAU）。
 */
@Service
public class ActivityLogQuery {

    private final ActivityLogMapper activityLogMapper;

    ActivityLogQuery(ActivityLogMapper activityLogMapper) {
        this.activityLogMapper = activityLogMapper;
    }

    public Map<LocalDate, Long> countDailyActiveUsers(Instant fromInclusive, Instant toExclusive, ZoneId zone) {
        Objects.requireNonNull(fromInclusive, "fromInclusive must not be null");
        Objects.requireNonNull(toExclusive, "toExclusive must not be null");
        Objects.requireNonNull(zone, "zone must not be null");
        if (!fromInclusive.isBefore(toExclusive)) {
            throw new IllegalArgumentException("fromInclusive must be before toExclusive");
        }
        return activityLogMapper
                .selectDailyActiveUsers(
                        fromInclusive.atOffset(ZoneOffset.UTC), toExclusive.atOffset(ZoneOffset.UTC), zone.getId())
                .stream()
                .collect(Collectors.toUnmodifiableMap(
                        ActivityLogMapper.DailyCountRow::statDate, ActivityLogMapper.DailyCountRow::count));
    }
}
