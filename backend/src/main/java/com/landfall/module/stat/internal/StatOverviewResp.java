package com.landfall.module.stat.internal;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;

/**
 * 管理后台活跃统计概览：总用户数、今日新增注册、今日 DAU 及近 7 日每日趋势。
 */
record StatOverviewResp(
        @Schema(description = "累计有效用户总数（不含已软删用户）", requiredMode = Schema.RequiredMode.REQUIRED) long totalUsers,
        @Schema(description = "今日新增注册用户数（Asia/Shanghai 自然日）", requiredMode = Schema.RequiredMode.REQUIRED)
                long todayNewUsers,
        @Schema(description = "今日活跃用户数 DAU（Asia/Shanghai 自然日去重用户数）", requiredMode = Schema.RequiredMode.REQUIRED)
                long todayDau,
        @Schema(description = "统计基准日期（Asia/Shanghai，格式 YYYY-MM-DD）", requiredMode = Schema.RequiredMode.REQUIRED)
                LocalDate asOfDate,
        @Schema(description = "近 7 日每日注册与活跃趋势（按日期升序，缺失日补 0）", requiredMode = Schema.RequiredMode.REQUIRED)
                List<DailyStatResp> dailyTrends) {

    StatOverviewResp {
        Objects.requireNonNull(asOfDate, "asOfDate must not be null");
        dailyTrends = List.copyOf(Objects.requireNonNull(dailyTrends, "dailyTrends must not be null"));
    }
}
