package com.landfall.module.auth.internal.account;

import java.util.UUID;

public record RoleBinding(UUID userId, UUID roleId, String roleCode, String roleName) {}
