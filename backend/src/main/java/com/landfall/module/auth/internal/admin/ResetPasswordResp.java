package com.landfall.module.auth.internal.admin;

import io.swagger.v3.oas.annotations.media.Schema;

record ResetPasswordResp(
        @Schema(description = "一次性 12 位随机临时密码（包含大写字母、小写字母与数字，仅本次响应返回）", requiredMode = Schema.RequiredMode.REQUIRED)
                String temporaryPassword) {}
