package com.landfall.module.auth.internal.account;

import java.time.Instant;
import java.util.UUID;

public record AccountPermission(UUID id, UUID parentId, String code, String name, int sortOrder, Instant createdAt) {

    static AccountPermission from(SysPermissionEntity entity) {
        return new AccountPermission(
                entity.getId(),
                entity.getParentId(),
                entity.getCode(),
                entity.getName(),
                entity.getSortOrder(),
                entity.getCreatedAt());
    }
}
