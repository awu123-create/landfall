package com.landfall.module.auth.internal.admin;

import com.landfall.module.auth.internal.account.AccountUser;
import com.landfall.module.auth.internal.account.UserStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

record AdminUserResp(
        @Schema(description = "用户主键 UUID", requiredMode = Schema.RequiredMode.REQUIRED) UUID userId,
        @Schema(description = "用户名", requiredMode = Schema.RequiredMode.REQUIRED) String username,
        @Schema(description = "邮箱", requiredMode = Schema.RequiredMode.REQUIRED) String email,
        @Schema(description = "昵称", requiredMode = Schema.RequiredMode.REQUIRED) String nickname,
        @Schema(description = "头像地址") String avatarUrl,
        @Schema(description = "账号状态", requiredMode = Schema.RequiredMode.REQUIRED) UserStatus status,
        @Schema(description = "已绑定角色列表", requiredMode = Schema.RequiredMode.REQUIRED) List<AdminUserRoleResp> roles,
        @Schema(description = "创建时间（ISO-8601）", requiredMode = Schema.RequiredMode.REQUIRED) Instant createdAt,
        @Schema(description = "最后更新时间（ISO-8601）", requiredMode = Schema.RequiredMode.REQUIRED) Instant updatedAt) {

    static AdminUserResp from(AccountUser user, List<AdminUserRoleResp> roles) {
        return new AdminUserResp(
                user.id(),
                user.username(),
                user.email(),
                user.nickname(),
                user.avatarUrl(),
                user.status(),
                List.copyOf(roles),
                user.createdAt(),
                user.updatedAt());
    }
}
