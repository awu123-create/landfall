package com.landfall.module.auth.internal.admin;

import com.landfall.module.auth.internal.identity.UserStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;

record UpdateUserStatusReq(
        @Schema(description = "目标账号状态（NORMAL / BANNED）", requiredMode = Schema.RequiredMode.REQUIRED)
                @NotNull(message = "账号状态不能为空") UserStatus status) {}
