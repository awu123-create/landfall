package com.landfall.module.auth.internal.account;

import java.util.List;

public record RbacSnapshot(long rbacVersion, List<String> roles, List<String> permissions) {

    public RbacSnapshot {
        roles = List.copyOf(roles);
        permissions = List.copyOf(permissions);
    }
}
