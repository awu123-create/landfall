package com.landfall.module.auth.internal.authorization;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.UUID;

record PermissionTreeNodeResp(
        @Schema(description = "权限点主键 UUID", requiredMode = Schema.RequiredMode.REQUIRED) UUID permissionId,
        @Schema(description = "PermissionCode 唯一编码", requiredMode = Schema.RequiredMode.REQUIRED) String code,
        @Schema(description = "权限点展示名称", requiredMode = Schema.RequiredMode.REQUIRED) String name,
        @Schema(description = "同级排序号", requiredMode = Schema.RequiredMode.REQUIRED) int sortOrder,
        // SpringDoc 对自引用集合叠加 @Schema/@ArraySchema 会丢失 items.$ref 或触发栈溢出，改用 @NotNull 声明非空数组契约。
        @NotNull List<PermissionTreeNodeResp> children) {

    PermissionTreeNodeResp {
        children = List.copyOf(children);
    }
}
