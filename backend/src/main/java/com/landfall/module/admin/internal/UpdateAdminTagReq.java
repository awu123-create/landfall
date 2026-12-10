package com.landfall.module.admin.internal;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 后台标签改名请求：标签名由 {@code TagModerationService} 统一去空白、去前导 # 并转小写后落库。
 */
record UpdateAdminTagReq(
        @Schema(description = "新的标签名（自动归一化：去首尾空白、去前导 #、转小写）", requiredMode = Schema.RequiredMode.REQUIRED)
                @NotBlank(message = "标签名不能为空") @Size(max = 50, message = "标签名长度不能超过 50 位") String name) {}
