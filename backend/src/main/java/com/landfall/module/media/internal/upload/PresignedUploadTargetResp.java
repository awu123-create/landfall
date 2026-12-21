package com.landfall.module.media.internal.upload;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.Map;

@Schema(description = "单对象预签名直传目标")
record PresignedUploadTargetResp(
        @Schema(description = "HTTP 方法（固定 PUT）", requiredMode = Schema.RequiredMode.REQUIRED) String method,
        @Schema(description = "对象存储预签名直传 URL", requiredMode = Schema.RequiredMode.REQUIRED) String url,
        @Schema(description = "直传时必须原样携带的签名请求头", requiredMode = Schema.RequiredMode.REQUIRED)
                Map<String, String> headers,
        @Schema(description = "预签名过期时间（ISO-8601）", requiredMode = Schema.RequiredMode.REQUIRED) String expiresAt) {}
