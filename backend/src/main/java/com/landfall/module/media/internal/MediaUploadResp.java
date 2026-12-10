package com.landfall.module.media.internal;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;

record MediaUploadResp(
        @Schema(description = "媒体素材 ID，发布作品时通过 assetIds 绑定", requiredMode = Schema.RequiredMode.REQUIRED) UUID assetId,
        @Schema(description = "媒体类型：IMAGE / VIDEO", requiredMode = Schema.RequiredMode.REQUIRED) String mediaType,
        @Schema(description = "原始文件相对路径", requiredMode = Schema.RequiredMode.REQUIRED) String rawUrl,
        @Schema(description = "缩略图相对路径；未生成时为 null") String thumbUrl,
        @Schema(description = "视频封面相对路径；未抽帧时为 null") String coverUrl,
        @Schema(description = "播放模式：IMAGE / RANGE / HLS", requiredMode = Schema.RequiredMode.REQUIRED) String playMode,
        @Schema(description = "原图宽度；视频或解码失败时为 null") Integer width,
        @Schema(description = "原图高度；视频或解码失败时为 null") Integer height,
        @Schema(description = "视频时长（秒）；未探测时为 null") Double durationSeconds,
        @Schema(description = "文件字节数", requiredMode = Schema.RequiredMode.REQUIRED) long sizeBytes) {}
