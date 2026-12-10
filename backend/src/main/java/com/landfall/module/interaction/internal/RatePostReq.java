package com.landfall.module.interaction.internal;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

/** 打分/改分请求：1~5 星，同一用户重复提交只更新原记录。 */
record RatePostReq(
        @NotNull @Min(1) @Max(5) @Schema(description = "1~5 星", requiredMode = Schema.RequiredMode.REQUIRED)
                Integer score) {}
