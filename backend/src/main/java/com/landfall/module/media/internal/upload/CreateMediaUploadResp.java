package com.landfall.module.media.internal.upload;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;

@Schema(description = "媒体直传预签名授权响应")
record CreateMediaUploadResp(
        @Schema(description = "媒体上传会话 ID", requiredMode = Schema.RequiredMode.REQUIRED) UUID sessionId,
        @Schema(description = "媒体类型：IMAGE / VIDEO", requiredMode = Schema.RequiredMode.REQUIRED) String mediaType,
        @Schema(description = "原始文件直传请求参数", requiredMode = Schema.RequiredMode.REQUIRED)
                PresignedUploadTargetResp originalUpload,
        @Schema(description = "派生缩略图或视频封面直传请求参数；未申请时为 null") PresignedUploadTargetResp derivedUpload) {}
