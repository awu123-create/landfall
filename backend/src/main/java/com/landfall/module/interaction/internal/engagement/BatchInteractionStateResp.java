package com.landfall.module.interaction.internal.engagement;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;

/** 批量互动状态行：列表/卡片页一次拿多作品的赞藏状态，避免逐卡请求。 */
record BatchInteractionStateResp(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID postId,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean liked,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) long likeCount,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean collected,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) long collectCount) {}
