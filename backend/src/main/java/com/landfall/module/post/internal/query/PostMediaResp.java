package com.landfall.module.post.internal.query;

import com.landfall.module.media.MediaAssetView;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;

/** 详情页与编辑草稿回显的媒体条目；所有 URL 均为限时预签名读取地址。 */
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
        Integer durationSeconds) {

    public static PostMediaResp from(MediaAssetView view) {
        return new PostMediaResp(
                view.assetId(),
                view.mediaType(),
                view.rawUrl(),
                view.coverUrl(),
                view.hlsUrl(),
                view.playMode(),
                view.width(),
                view.height(),
                view.durationSeconds());
    }
}
