package com.landfall.module.ai.internal;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;

@Schema(description = "发布页 AI 助手请求")
record AiPublishAssistReq(
        @Schema(description = "作品标题", requiredMode = Schema.RequiredMode.REQUIRED)
                @NotBlank(message = "标题不能为空") @Size(max = 100, message = "标题不能超过 100 字") String title,
        @Schema(description = "作品正文（可选）") @Size(max = 10000, message = "正文不能超过 10000 字") String content,
        @Schema(description = "已选标签（用于去重推荐）") @Size(max = 10, message = "已有标签最多 10 个") List<String> existingTags,
        @Schema(description = "助手模式：TAGS / POLISH / SUMMARY / ALL，默认 ALL") AiAssistMode mode) {}
