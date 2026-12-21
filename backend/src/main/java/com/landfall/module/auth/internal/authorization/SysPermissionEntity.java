package com.landfall.module.auth.internal.authorization;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.Instant;
import java.util.UUID;

@TableName("sys_permission")
class SysPermissionEntity {

    @TableId
    private UUID id;

    private UUID parentId;
    private String code;
    private String name;
    private Integer sortOrder;
    private Instant createdAt;

    SysPermissionEntity() {}

    SysPermissionEntity(UUID id, UUID parentId, String code, String name, Integer sortOrder) {
        this.id = id;
        this.parentId = parentId;
        this.code = code;
        this.name = name;
        this.sortOrder = sortOrder;
    }

    UUID getId() {
        return id;
    }

    UUID getParentId() {
        return parentId;
    }

    String getCode() {
        return code;
    }

    String getName() {
        return name;
    }

    Integer getSortOrder() {
        return sortOrder;
    }

    Instant getCreatedAt() {
        return createdAt;
    }
}
