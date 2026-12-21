package com.landfall.module.auth.internal.admin;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.UUID;

record ReplaceUserRolesReq(
        @Schema(description = "全量覆盖的角色 UUID 列表（可为空数组）", requiredMode = Schema.RequiredMode.REQUIRED)
                @NotNull(message = "角色列表不能为空") List<@NotNull(message = "角色 ID 不能为空") UUID> roleIds) {}
