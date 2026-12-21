package com.landfall.module.auth.internal.authorization;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

record CreateRoleReq(
        @Schema(description = "角色唯一编码（自动去除首尾空白）", requiredMode = Schema.RequiredMode.REQUIRED)
                @NotBlank(message = "角色编码不能为空") @Size(max = 64, message = "角色编码长度不能超过 64 位") String code,
        @Schema(description = "角色名称（自动去除首尾空白）", requiredMode = Schema.RequiredMode.REQUIRED)
                @NotBlank(message = "角色名称不能为空") @Size(max = 64, message = "角色名称长度不能超过 64 位") String name,
        @Schema(description = "角色描述（可选，缺省或 null 归一化为空字符串）") @Size(max = 255, message = "角色描述长度不能超过 255 位") String description) {

    CreateRoleReq {
        code = code == null ? null : code.trim();
        name = name == null ? null : name.trim();
        description = description == null ? "" : description.trim();
    }
}
