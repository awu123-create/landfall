package com.landfall.module.auth.internal.authorization;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

record AdminRoleResp(
        @Schema(description = "角色主键 UUID", requiredMode = Schema.RequiredMode.REQUIRED) UUID roleId,
        @Schema(description = "角色唯一编码", requiredMode = Schema.RequiredMode.REQUIRED) String code,
        @Schema(description = "角色名称", requiredMode = Schema.RequiredMode.REQUIRED) String name,
        @Schema(description = "角色描述", requiredMode = Schema.RequiredMode.REQUIRED) String description,
        @Schema(description = "是否系统内置保护角色", requiredMode = Schema.RequiredMode.REQUIRED) boolean builtin,
        @Schema(description = "已绑定权限点 UUID 列表", requiredMode = Schema.RequiredMode.REQUIRED) List<UUID> permissionIds,
        @Schema(description = "已绑定权限点编码列表（与 permissionIds 同序）", requiredMode = Schema.RequiredMode.REQUIRED)
                List<String> permissionCodes,
        @Schema(description = "创建时间（ISO-8601）", requiredMode = Schema.RequiredMode.REQUIRED) Instant createdAt,
        @Schema(description = "最后更新时间（ISO-8601）", requiredMode = Schema.RequiredMode.REQUIRED) Instant updatedAt) {

    static AdminRoleResp from(SysRoleEntity role, Collection<SysPermissionEntity> permissions) {
        List<SysPermissionEntity> sorted =
                permissions.stream().sorted(AdminRbacService.PERMISSION_ORDER).toList();
        return new AdminRoleResp(
                role.getId(),
                role.getCode(),
                role.getName(),
                role.getDescription(),
                Boolean.TRUE.equals(role.getBuiltin()),
                sorted.stream().map(SysPermissionEntity::getId).toList(),
                sorted.stream().map(SysPermissionEntity::getCode).toList(),
                role.getCreatedAt(),
                role.getUpdatedAt());
    }
}
