package com.landfall.module.ai.internal;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

@Schema(description = "发布页 AI 助手响应")
record AiPublishAssistResp(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<String> suggestedTags,
        String polishedTitle,
        String polishedContent,
        String summary,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String model,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int remainingDailyQuota) {}
