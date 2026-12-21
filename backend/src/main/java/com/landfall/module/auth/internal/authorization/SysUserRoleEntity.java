package com.landfall.module.auth.internal.authorization;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.Instant;
import java.util.UUID;

@TableName("sys_user_role")
public class SysUserRoleEntity {

    @TableId
    private UUID id;

    private UUID userId;
    private UUID roleId;
    private Instant createdAt;

    SysUserRoleEntity() {}

    public SysUserRoleEntity(UUID userId, UUID roleId) {
        this.userId = userId;
        this.roleId = roleId;
    }

    UUID getId() {
        return id;
    }

    public UUID getUserId() {
        return userId;
    }

    public UUID getRoleId() {
        return roleId;
    }

    Instant getCreatedAt() {
        return createdAt;
    }
}
