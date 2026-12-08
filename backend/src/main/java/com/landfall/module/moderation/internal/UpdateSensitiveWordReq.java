package com.landfall.module.moderation.internal;

import com.landfall.module.moderation.SensitiveWordLevel;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

record UpdateSensitiveWordReq(
        @Schema(description = "敏感词文本（服务端自动去首尾空白并转小写归一化）", requiredMode = Schema.RequiredMode.REQUIRED)
                @NotBlank(message = "敏感词不能为空") @Size(max = 64, message = "敏感词长度不能超过 64 个字符") String word,
        @Schema(description = "敏感词级别：HIGH / NORMAL", requiredMode = Schema.RequiredMode.REQUIRED)
                @NotNull(message = "敏感词级别不能为空") SensitiveWordLevel level,
        @Schema(description = "词条分类（缺省为 GENERAL）") @Size(max = 32, message = "分类长度不能超过 32 个字符") String category,
        @Schema(description = "是否启用", requiredMode = Schema.RequiredMode.REQUIRED) @NotNull(message = "启用状态不能为空") Boolean enabled) {}
