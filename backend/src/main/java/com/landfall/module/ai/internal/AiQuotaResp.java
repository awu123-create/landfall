package com.landfall.module.ai.internal;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDate;

@Schema(description = "当前用户 AI 每日配额概览")
record AiQuotaResp(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int dailyLimit,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int remaining,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) LocalDate resetDate) {}
