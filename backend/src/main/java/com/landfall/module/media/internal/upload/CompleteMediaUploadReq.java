package com.landfall.module.media.internal.upload;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Positive;

@Schema(description = "确认媒体直传完成请求")
record CompleteMediaUploadReq(
        @Schema(description = "原图或视频像素宽度（可选展示元数据）") @Positive(message = "宽度必须大于 0") Integer width,
        @Schema(description = "原图或视频像素高度（可选展示元数据）") @Positive(message = "高度必须大于 0") Integer height,
        @Schema(description = "视频时长（秒，可选展示元数据）") @Positive(message = "视频时长必须大于 0") Double durationSeconds,
        @Schema(description = "派生缩略图或封面是否已完成直传", requiredMode = Schema.RequiredMode.REQUIRED)
                boolean derivedUploaded) {}
