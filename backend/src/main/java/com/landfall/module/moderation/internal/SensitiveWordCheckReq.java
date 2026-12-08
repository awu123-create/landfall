package com.landfall.module.moderation.internal;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

record SensitiveWordCheckReq(
        @Schema(description = "待检测文本", requiredMode = Schema.RequiredMode.REQUIRED)
                @NotBlank(message = "待检测文本不能为空") @Size(max = 5000, message = "待检测文本不能超过 5000 个字符") String text) {}
