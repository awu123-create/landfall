package com.landfall.module.auth.internal.account;

import java.time.Instant;
import java.util.UUID;

public record AccountRole(
        UUID id, String code, String name, String description, boolean builtin, Instant createdAt, Instant updatedAt) {

    static AccountRole from(SysRoleEntity entity) {
        return new AccountRole(
                entity.getId(),
                entity.getCode(),
                entity.getName(),
                entity.getDescription(),
                Boolean.TRUE.equals(entity.getBuiltin()),
                entity.getCreatedAt(),
                entity.getUpdatedAt());
    }
}
