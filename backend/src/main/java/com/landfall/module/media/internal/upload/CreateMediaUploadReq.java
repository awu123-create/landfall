package com.landfall.module.media.internal.upload;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;

@Schema(description = "申请媒体直传预签名授权请求")
record CreateMediaUploadReq(
        @Schema(description = "原始文件名（含扩展名，如 photo.jpg、clip.mp4）", requiredMode = Schema.RequiredMode.REQUIRED)
                @NotBlank(message = "文件名不能为空") String fileName,
        @Schema(
                        description = "原始文件 MIME 类型（image/jpeg、image/png、video/mp4）",
                        requiredMode = Schema.RequiredMode.REQUIRED)
                @NotBlank(message = "文件 MIME 类型不能为空") String contentType,
        @Schema(description = "原始文件字节数（1 ~ 50MB）", requiredMode = Schema.RequiredMode.REQUIRED)
                @Positive(message = "文件大小必须大于 0") long sizeBytes,
        @Schema(description = "原始文件 SHA-256 十六进制小写摘要（64 字符）", requiredMode = Schema.RequiredMode.REQUIRED)
                @NotBlank(message = "文件 SHA-256 摘要不能为空") @Pattern(regexp = "^[0-9a-f]{64}$", message = "SHA-256 摘要必须为 64 位小写十六进制字符") String sha256,
        @Schema(description = "可选派生文件（图片 JPEG 缩略图或视频首帧 JPEG 封面）直传声明") @Valid DerivedUploadSpecReq derived) {}
