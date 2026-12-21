package com.landfall.module.media.internal.upload;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;

@Schema(description = "已完成直传校验的媒体素材（UNBOUND）")
record MediaUploadResp(
        @Schema(description = "媒体素材 ID，发布作品时通过 assetIds 绑定", requiredMode = Schema.RequiredMode.REQUIRED) UUID assetId,
        @Schema(description = "媒体类型：IMAGE / VIDEO", requiredMode = Schema.RequiredMode.REQUIRED) String mediaType,
        @Schema(description = "原始文件限时预签名读取 URL", requiredMode = Schema.RequiredMode.REQUIRED) String rawUrl,
        @Schema(description = "图片缩略图限时预签名读取 URL；未生成时为 null") String thumbUrl,
        @Schema(description = "视频封面限时预签名读取 URL；未生成时为 null") String coverUrl,
        @Schema(description = "播放模式：IMAGE / RANGE / HLS", requiredMode = Schema.RequiredMode.REQUIRED) String playMode,
        @Schema(description = "原图或视频宽度；未知时为 null") Integer width,
        @Schema(description = "原图或视频高度；未知时为 null") Integer height,
        @Schema(description = "视频时长（秒）；非视频或未知时为 null") Double durationSeconds,
        @Schema(description = "原始文件字节数", requiredMode = Schema.RequiredMode.REQUIRED) long sizeBytes) {}
