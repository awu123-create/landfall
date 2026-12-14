package com.landfall.common.activity;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

/**
 * 跨模块活跃行为流水聚合查询器：提供按自然日汇总 DAU 与发帖量、读取用户近期作品互动行为流水
 * 以及窗口内活跃用户排行四种只读能力。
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

    public List<UserPostActivity> findRecentPostActivities(UUID userId, Instant sinceInclusive, int limit) {
        Objects.requireNonNull(userId, "userId must not be null");
        Objects.requireNonNull(sinceInclusive, "sinceInclusive must not be null");
        if (limit <= 0) {
            throw new IllegalArgumentException("limit must be positive");
        }
        return activityLogMapper
                .selectRecentPostActivities(userId, sinceInclusive.atOffset(ZoneOffset.UTC), limit)
                .stream()
                .map(row -> new UserPostActivity(
                        row.targetId(), row.actionType(), row.createdAt().toInstant()))
                .toList();
    }

    public Map<LocalDate, Long> countDailyPostCreations(Instant fromInclusive, Instant toExclusive, ZoneId zone) {
        Objects.requireNonNull(fromInclusive, "fromInclusive must not be null");
        Objects.requireNonNull(toExclusive, "toExclusive must not be null");
        Objects.requireNonNull(zone, "zone must not be null");
        if (!fromInclusive.isBefore(toExclusive)) {
            throw new IllegalArgumentException("fromInclusive must be before toExclusive");
        }
        return activityLogMapper
                .selectDailyPostCreations(
                        fromInclusive.atOffset(ZoneOffset.UTC), toExclusive.atOffset(ZoneOffset.UTC), zone.getId())
                .stream()
                .collect(Collectors.toUnmodifiableMap(
                        ActivityLogMapper.DailyCountRow::statDate, ActivityLogMapper.DailyCountRow::count));
    }

    public List<UserActivityCount> findTopActiveUsers(Instant fromInclusive, Instant toExclusive, int limit) {
        Objects.requireNonNull(fromInclusive, "fromInclusive must not be null");
        Objects.requireNonNull(toExclusive, "toExclusive must not be null");
        if (!fromInclusive.isBefore(toExclusive)) {
            throw new IllegalArgumentException("fromInclusive must be before toExclusive");
        }
        if (limit <= 0) {
            throw new IllegalArgumentException("limit must be positive");
        }
        return activityLogMapper
                .selectTopActiveUsers(
                        fromInclusive.atOffset(ZoneOffset.UTC), toExclusive.atOffset(ZoneOffset.UTC), limit)
                .stream()
                .map(row -> new UserActivityCount(row.userId(), row.actionCount()))
                .toList();
    }
}
