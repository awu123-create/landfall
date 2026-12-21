package com.landfall.module.interaction.internal.rating;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 作品评分状态：均分/人数与当前访问者自己的评分，供详情页 RatingBox 直接渲染。
 */
record PostRatingStateResp(
        @Schema(description = "作品平均分（保留两位小数）", requiredMode = Schema.RequiredMode.REQUIRED) double avg,
        @Schema(description = "参与评分人数", requiredMode = Schema.RequiredMode.REQUIRED) long count,
        @Schema(description = "当前访问者自己的评分；未登录或未评分时为 null") Integer myScore) {}
