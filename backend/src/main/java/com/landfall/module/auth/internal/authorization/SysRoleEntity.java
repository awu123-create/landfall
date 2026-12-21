package com.landfall.module.auth.internal.authorization;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.Instant;
import java.util.UUID;

@TableName("sys_role")
public class SysRoleEntity {

    @TableId
    private UUID id;

    private String code;
    private String name;
    private String description;

    @TableField("is_builtin")
    private Boolean builtin;

    private Instant createdAt;
    private Instant updatedAt;

    static SysRoleEntity newCustomRole(String code, String name, String description, Instant now) {
        SysRoleEntity role = new SysRoleEntity();
        role.code = code;
        role.name = name;
        role.description = description;
        role.builtin = false;
        role.createdAt = now;
        role.updatedAt = now;
        return role;
    }

    void updateMetadata(String name, String description, Instant updatedAt) {
        this.name = name;
        this.description = description;
        this.updatedAt = updatedAt;
    }

    void touch(Instant updatedAt) {
        this.updatedAt = updatedAt;
    }

    public UUID getId() {
        return id;
    }

    public String getCode() {
        return code;
    }

    String getName() {
        return name;
    }

    String getDescription() {
        return description;
    }

    Boolean getBuiltin() {
        return builtin;
    }

    Instant getCreatedAt() {
        return createdAt;
    }

    Instant getUpdatedAt() {
        return updatedAt;
    }
}
