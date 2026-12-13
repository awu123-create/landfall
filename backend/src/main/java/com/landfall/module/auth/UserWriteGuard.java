package com.landfall.module.auth;

import java.util.Objects;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 跨模块写事务入口的活跃账号共享锁守卫。
 *
 * <p>必须在已开启的数据库事务内调用：对当前操作者（及双边写操作的目标用户）按 UUID 升序加 {@code sys_user FOR SHARE}，
 * 与后台软删用户的 {@code FOR UPDATE} 严格互斥，消除软删期间在途请求回写孤儿关注、作品与互动记录的竞态窗口。
 */
public class UserWriteGuard {

    private final Consumer<UUID> actorLocker;
    private final BiConsumer<UUID, UUID> actorAndTargetLocker;

    public UserWriteGuard(Consumer<UUID> actorLocker, BiConsumer<UUID, UUID> actorAndTargetLocker) {
        this.actorLocker = Objects.requireNonNull(actorLocker, "actorLocker must not be null");
        this.actorAndTargetLocker =
                Objects.requireNonNull(actorAndTargetLocker, "actorAndTargetLocker must not be null");
    }

    /** 锁定并校验当前登录操作者仍未软删且未被封禁（违者抛 {@code 20006} / {@code 20004}）。 */
    public void lockActiveActor(UUID actorId) {
        Objects.requireNonNull(actorId, "actorId must not be null");
        requireActiveTransaction();
        actorLocker.accept(actorId);
    }

    /** 按 UUID 升序锁定操作者与目标用户：操作者异常抛 {@code 20006}/{@code 20004}，目标不存在或已软删抛 {@code 50002}。 */
    public void lockActiveActorAndTarget(UUID actorId, UUID targetUserId) {
        Objects.requireNonNull(actorId, "actorId must not be null");
        Objects.requireNonNull(targetUserId, "targetUserId must not be null");
        requireActiveTransaction();
        actorAndTargetLocker.accept(actorId, targetUserId);
    }

    private static void requireActiveTransaction() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("UserWriteGuard requires an active database transaction");
        }
    }
}
