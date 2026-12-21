package com.landfall.module.media.internal.upload;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;

@Schema(description = "客户端生成的派生 JPEG 缩略图或视频首帧封面直传声明")
record DerivedUploadSpecReq(
        @Schema(description = "派生文件 MIME 类型（固定 image/jpeg）", requiredMode = Schema.RequiredMode.REQUIRED)
                @NotBlank(message = "派生文件 MIME 类型不能为空") String contentType,
        @Schema(description = "派生文件字节数（1 ~ 5MB）", requiredMode = Schema.RequiredMode.REQUIRED)
                @Positive(message = "派生文件大小必须大于 0") long sizeBytes,
        @Schema(description = "派生文件 SHA-256 十六进制小写摘要（64 字符）", requiredMode = Schema.RequiredMode.REQUIRED)
                @NotBlank(message = "派生文件 SHA-256 摘要不能为空") @Pattern(regexp = "^[0-9a-f]{64}$", message = "派生文件 SHA-256 摘要必须为 64 位小写十六进制字符") String sha256) {}
