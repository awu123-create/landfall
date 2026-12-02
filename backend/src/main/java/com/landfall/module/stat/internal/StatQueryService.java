package com.landfall.module.stat.internal;

import com.landfall.common.activity.ActivityLogQuery;
import com.landfall.module.auth.UserRegistrationMetrics;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * 管理后台活跃统计概览查询服务：统一按 {@code Asia/Shanghai} 左闭右开自然日窗口聚合总用户、今日新增注册、今日 DAU 与近 7 日趋势。
 */
@Service
class StatQueryService {

    static final ZoneId STAT_ZONE = ZoneId.of("Asia/Shanghai");
    static final int TREND_DAYS = 7;

    private final UserRegistrationMetrics userRegistrationMetrics;
    private final ActivityLogQuery activityLogQuery;
    private final Clock clock;

    @Autowired
    StatQueryService(UserRegistrationMetrics userRegistrationMetrics, ActivityLogQuery activityLogQuery) {
        this(userRegistrationMetrics, activityLogQuery, Clock.system(STAT_ZONE));
    }

    StatQueryService(UserRegistrationMetrics userRegistrationMetrics, ActivityLogQuery activityLogQuery, Clock clock) {
        this.userRegistrationMetrics =
                Objects.requireNonNull(userRegistrationMetrics, "userRegistrationMetrics must not be null");
        this.activityLogQuery = Objects.requireNonNull(activityLogQuery, "activityLogQuery must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    StatOverviewResp overview() {
        LocalDate today = LocalDate.now(clock.withZone(STAT_ZONE));
        LocalDate startDate = today.minusDays(TREND_DAYS - 1L);
        Instant fromInclusive = startDate.atStartOfDay(STAT_ZONE).toInstant();
        Instant toExclusive = today.plusDays(1L).atStartOfDay(STAT_ZONE).toInstant();

        long totalUsers = userRegistrationMetrics.countActiveUsers();
        Map<LocalDate, Long> dailyRegistrations =
                userRegistrationMetrics.countDailyRegistrations(fromInclusive, toExclusive, STAT_ZONE);
        Map<LocalDate, Long> dailyDau = activityLogQuery.countDailyActiveUsers(fromInclusive, toExclusive, STAT_ZONE);

        List<DailyStatResp> dailyTrends = new ArrayList<>(TREND_DAYS);
        for (int i = 0; i < TREND_DAYS; i++) {
            LocalDate date = startDate.plusDays(i);
            dailyTrends.add(new DailyStatResp(
                    date, dailyRegistrations.getOrDefault(date, 0L), dailyDau.getOrDefault(date, 0L)));
        }

        return new StatOverviewResp(
                totalUsers,
                dailyRegistrations.getOrDefault(today, 0L),
                dailyDau.getOrDefault(today, 0L),
                today,
                dailyTrends);
    }
}
