package com.landfall.module.auth;

import java.util.Objects;
import java.util.UUID;

/**
 * 用户被后台逻辑软删除（写入 {@code sys_user.deleted_at}）时，在同一数据库事务内同步发布的领域事件。
 *
 * @param userId 被软删除用户的唯一标识
 */
public record UserSoftDeletedEvent(UUID userId) {

    public UserSoftDeletedEvent {
        Objects.requireNonNull(userId, "userId must not be null");
    }
}
