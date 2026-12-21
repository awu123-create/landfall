package com.landfall.module.post.internal.query;

import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;

@Schema(description = "评分汇总")
public record PostRatingResp(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) BigDecimal avg,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int count) {}
