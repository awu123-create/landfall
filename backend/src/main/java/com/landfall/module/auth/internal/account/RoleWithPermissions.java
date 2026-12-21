package com.landfall.module.auth.internal.account;

import java.util.List;

public record RoleWithPermissions(AccountRole role, List<AccountPermission> permissions) {

    public RoleWithPermissions {
        permissions = List.copyOf(permissions);
    }
}
