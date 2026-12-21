package com.landfall.module.media.internal.upload;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

record MediaUploadConfigResp(
        @Schema(description = "单张图片字节上限", requiredMode = Schema.RequiredMode.REQUIRED) long maxImageBytes,
        @Schema(description = "单个视频字节上限", requiredMode = Schema.RequiredMode.REQUIRED) long maxVideoBytes,
        @Schema(description = "单篇作品图片数量上限", requiredMode = Schema.RequiredMode.REQUIRED) int maxImagesPerPost,
        @Schema(description = "允许的图片 MIME 类型", requiredMode = Schema.RequiredMode.REQUIRED)
                List<String> allowedImageTypes,
        @Schema(description = "允许的视频 MIME 类型", requiredMode = Schema.RequiredMode.REQUIRED)
                List<String> allowedVideoTypes,
        @Schema(description = "视频时长上限（秒）", requiredMode = Schema.RequiredMode.REQUIRED) int maxVideoDurationSeconds) {}
