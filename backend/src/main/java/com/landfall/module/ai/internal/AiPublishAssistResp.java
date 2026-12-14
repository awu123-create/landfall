package com.landfall.module.ai.internal;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

@Schema(description = "发布页 AI 创作助手响应")
record AiPublishAssistResp(
        @Schema(description = "推荐标签（去 # 与小写归一化，最多 8 个、单个不超过 20 字）", requiredMode = Schema.RequiredMode.REQUIRED)
                List<String> suggestedTags,
        @Schema(description = "润色后的正文建议", requiredMode = Schema.RequiredMode.REQUIRED) String polishedContent,
        @Schema(description = "一句话作品摘要", requiredMode = Schema.RequiredMode.REQUIRED) String summary) {}
