package com.landfall.module.ai.internal;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;

@Schema(description = "发布页 AI 创作助手请求")
record AiPublishAssistReq(
        @Schema(description = "作品标题（与正文至少一项非空）") String title,
        @Schema(description = "作品正文（与标题至少一项非空）") String content,
        @Schema(description = "已选标签（可选，用于去重）") @Size(max = 10, message = "已有标签最多 10 个") List<@NotBlank(message = "已有标签不能为空白") @Size(min = 1, max = 50, message = "单个已有标签长度需在 1~50 之间") String>
                        existingTags) {}
