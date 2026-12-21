package com.landfall.module.auth.internal.admin;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;

record AdminUserRoleResp(
        @Schema(description = "角色主键 UUID", requiredMode = Schema.RequiredMode.REQUIRED) UUID roleId,
        @Schema(description = "角色唯一编码", requiredMode = Schema.RequiredMode.REQUIRED) String code,
        @Schema(description = "角色名称", requiredMode = Schema.RequiredMode.REQUIRED) String name) {}
