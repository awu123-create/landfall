package com.landfall.module.stat.internal;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDate;
import java.util.Objects;

/**
 * 单个自然日（Asia/Shanghai）的新增注册、日活（DAU）与新增有效公开作品统计点。
 */
record DailyStatResp(
        @Schema(description = "统计日期（Asia/Shanghai，格式 YYYY-MM-DD）", requiredMode = Schema.RequiredMode.REQUIRED)
                LocalDate date,
        @Schema(description = "当日新增注册用户数", requiredMode = Schema.RequiredMode.REQUIRED) long newUsers,
        @Schema(description = "当日有活跃行为且查询时未软删的去重用户数（DAU）", requiredMode = Schema.RequiredMode.REQUIRED) long dau,
        @Schema(
                        description = "当日创建且查询时仍为 PUBLISHED + PUBLIC 的有效公开作品数（排除 PRIVATE、FRIENDS、TAKEDOWN、DELETED）",
                        requiredMode = Schema.RequiredMode.REQUIRED)
                long postCount) {

    DailyStatResp {
        Objects.requireNonNull(date, "date must not be null");
    }
}
