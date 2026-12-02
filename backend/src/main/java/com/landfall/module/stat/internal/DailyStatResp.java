package com.landfall.module.stat.internal;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDate;
import java.util.Objects;

/**
 * 单个自然日（Asia/Shanghai）的新增注册与日活（DAU）统计点。
 */
record DailyStatResp(
        @Schema(description = "统计日期（Asia/Shanghai，格式 YYYY-MM-DD）", requiredMode = Schema.RequiredMode.REQUIRED)
                LocalDate date,
        @Schema(description = "当日新增注册用户数", requiredMode = Schema.RequiredMode.REQUIRED) long newUsers,
        @Schema(description = "当日活跃用户数（DAU）", requiredMode = Schema.RequiredMode.REQUIRED) long dau) {

    DailyStatResp {
        Objects.requireNonNull(date, "date must not be null");
    }
}
