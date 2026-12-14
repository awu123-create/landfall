package com.landfall.module.ai.internal;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Schema(description = "详情页 AI 正文与评论双总结")
record AiPostSummaryResp(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID postId,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String contentSummary,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String commentSummary,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<String> highlights,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int analyzedCommentCount,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String model,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int remainingDailyQuota,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Instant generatedAt) {}
