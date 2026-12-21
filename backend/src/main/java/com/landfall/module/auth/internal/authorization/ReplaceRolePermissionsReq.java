package com.landfall.module.auth.internal.authorization;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.UUID;

record ReplaceRolePermissionsReq(
        @Schema(description = "全量覆盖的权限点 UUID 列表（可为空数组）", requiredMode = Schema.RequiredMode.REQUIRED)
                @NotNull(message = "权限点列表不能为空") List<@NotNull(message = "权限点 ID 不能为空") UUID> permissionIds) {}
