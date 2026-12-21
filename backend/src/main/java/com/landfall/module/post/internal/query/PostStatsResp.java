package com.landfall.module.post.internal.query;

import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;

@Schema(description = "作品互动统计")
public record PostStatsResp(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int likeCount,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int collectCount,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int commentCount,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int ratingCount,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) BigDecimal ratingAvg) {}
