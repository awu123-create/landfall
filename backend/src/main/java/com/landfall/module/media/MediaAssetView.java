package com.landfall.module.media;

import java.util.UUID;

/**
 * 作品已绑定媒体素材的跨模块只读视图；所有 URL 均已签发为限时预签名读取地址。
 */
public record MediaAssetView(
        UUID assetId,
        String mediaType,
        String rawUrl,
        String coverUrl,
        String hlsUrl,
        String playMode,
        Integer width,
        Integer height,
        Integer durationSeconds) {}
