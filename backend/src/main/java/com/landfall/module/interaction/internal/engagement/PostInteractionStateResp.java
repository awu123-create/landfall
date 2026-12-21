package com.landfall.module.interaction.internal.engagement;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 作品互动状态：点赞与收藏的即时结果，调用方直接用返回值刷新按钮与计数，无需二次查询。
 */
record PostInteractionStateResp(
        @Schema(description = "当前访问者是否已点赞该作品", requiredMode = Schema.RequiredMode.REQUIRED) boolean liked,
        @Schema(description = "作品点赞总数", requiredMode = Schema.RequiredMode.REQUIRED) long likeCount,
        @Schema(description = "当前访问者是否已收藏该作品", requiredMode = Schema.RequiredMode.REQUIRED) boolean collected,
        @Schema(description = "作品收藏总数", requiredMode = Schema.RequiredMode.REQUIRED) long collectCount) {}
