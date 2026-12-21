package com.landfall.module.auth.internal.account;

import java.util.List;
import java.util.UUID;

public record RolePermissionUpdate(RoleWithPermissions role, List<UUID> affectedUserIds) {

    public RolePermissionUpdate {
        affectedUserIds = List.copyOf(affectedUserIds);
    }
}
