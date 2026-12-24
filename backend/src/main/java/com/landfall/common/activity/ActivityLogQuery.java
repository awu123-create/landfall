package com.landfall.common.activity;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * 跨模块活跃行为流水聚合查询器：提供按自然日读取活跃去重用户 ID、读取用户近期作品互动行为流水
 * 以及窗口内活跃用户排行三种只读能力。
 */
@Service
public class ActivityLogQuery {

    private final ActivityLogMapper activityLogMapper;

    ActivityLogQuery(ActivityLogMapper activityLogMapper) {
        this.activityLogMapper = activityLogMapper;
    }

    /**
     * 按 {@code zone} 自然日返回窗口内当日有行为记录的去重用户 ID；是否已软删由调用方经 {@code UserDirectory} 过滤。
     */
    public Map<LocalDate, List<UUID>> findDailyActiveUserIds(Instant fromInclusive, Instant toExclusive, ZoneId zone) {
        Objects.requireNonNull(fromInclusive, "fromInclusive must not be null");
        Objects.requireNonNull(toExclusive, "toExclusive must not be null");
        Objects.requireNonNull(zone, "zone must not be null");
        if (!fromInclusive.isBefore(toExclusive)) {
            throw new IllegalArgumentException("fromInclusive must be before toExclusive");
        }
        Map<LocalDate, List<UUID>> daily = new LinkedHashMap<>();
        for (ActivityLogMapper.DailyActiveUserRow row : activityLogMapper.selectDailyActiveUserIds(
                fromInclusive.atOffset(ZoneOffset.UTC), toExclusive.atOffset(ZoneOffset.UTC), zone.getId())) {
            daily.computeIfAbsent(row.statDate(), ignored -> new ArrayList<>()).add(row.userId());
        }
        Map<LocalDate, List<UUID>> immutable = new LinkedHashMap<>();
        daily.forEach((date, userIds) -> immutable.put(date, List.copyOf(userIds)));
        return Map.copyOf(immutable);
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

    /** 按 {@code action_count DESC, user_id ASC} 稳定读取活跃用户候选切片，供上层分批过滤软删账号。 */
    public List<UserActivityCount> findTopActiveUsers(
            Instant fromInclusive, Instant toExclusive, int limit, int offset) {
        Objects.requireNonNull(fromInclusive, "fromInclusive must not be null");
        Objects.requireNonNull(toExclusive, "toExclusive must not be null");
        if (!fromInclusive.isBefore(toExclusive)) {
            throw new IllegalArgumentException("fromInclusive must be before toExclusive");
        }
        if (limit <= 0) {
            throw new IllegalArgumentException("limit must be positive");
        }
        if (offset < 0) {
            throw new IllegalArgumentException("offset must not be negative");
        }
        return activityLogMapper
                .selectTopActiveUsers(
                        fromInclusive.atOffset(ZoneOffset.UTC), toExclusive.atOffset(ZoneOffset.UTC), limit, offset)
                .stream()
                .map(row -> new UserActivityCount(row.userId(), row.actionCount()))
                .toList();
    }
}
