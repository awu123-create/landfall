package com.landfall.module.ai.internal;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "作品详情页正文与可见评论双总结响应")
record AiPostSummaryResp(
        @Schema(description = "作品正文核心总结", requiredMode = Schema.RequiredMode.REQUIRED) String postSummary,
        @Schema(description = "可见评论区观点总结", requiredMode = Schema.RequiredMode.REQUIRED) String commentSummary) {}
