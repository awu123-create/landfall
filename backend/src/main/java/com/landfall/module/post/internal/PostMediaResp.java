package com.landfall.module.post.internal;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;

/** 详情页的媒体条目；`width` / `height` / `durationSeconds` 取自 `media_assets.metadata`。 */
@Schema(description = "作品媒体项")
public record PostMediaResp(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID assetId,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String mediaType,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String rawUrl,
        String coverUrl,
        String hlsUrl,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String playMode,
        Integer width,
        Integer height,
        Integer durationSeconds) {}
