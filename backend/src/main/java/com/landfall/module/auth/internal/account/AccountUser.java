package com.landfall.module.auth.internal.account;

import java.time.Instant;
import java.util.UUID;

public record AccountUser(
        UUID id,
        String username,
        String email,
        String passwordHash,
        String nickname,
        String avatarUrl,
        String bio,
        UserStatus status,
        long rbacVersion,
        Instant createdAt,
        Instant updatedAt) {

    static AccountUser from(SysUserEntity entity) {
        return new AccountUser(
                entity.getId(),
                entity.getUsername(),
                entity.getEmail(),
                entity.getPasswordHash(),
                entity.getNickname(),
                entity.getAvatarUrl(),
                entity.getBio(),
                entity.getStatus(),
                entity.getRbacVersion(),
                entity.getCreatedAt(),
                entity.getUpdatedAt());
    }
}
