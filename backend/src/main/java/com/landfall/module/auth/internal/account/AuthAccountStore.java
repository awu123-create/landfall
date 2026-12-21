package com.landfall.module.auth.internal.account;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.module.auth.UserSoftDeletedEvent;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * {@code sys_user} 与用户角色绑定的领域存储组件：封装事务边界、锁序与数据库访问细节，向上层暴露只读视图。
 */
@Component
public class AuthAccountStore {

    private static final String ROLE_USER = "ROLE_USER";

    private final SysUserMapper sysUserMapper;
    private final SysRoleMapper sysRoleMapper;
    private final SysUserRoleMapper sysUserRoleMapper;
    private final TransactionTemplate transactionTemplate;
    private final ApplicationEventPublisher eventPublisher;

    AuthAccountStore(
            SysUserMapper sysUserMapper,
            SysRoleMapper sysRoleMapper,
            SysUserRoleMapper sysUserRoleMapper,
            TransactionTemplate transactionTemplate,
            ApplicationEventPublisher eventPublisher) {
        this.sysUserMapper = sysUserMapper;
        this.sysRoleMapper = sysRoleMapper;
        this.sysUserRoleMapper = sysUserRoleMapper;
        this.transactionTemplate = transactionTemplate;
        this.eventPublisher = eventPublisher;
    }

    public Optional<AccountUser> findActiveById(UUID userId) {
        return Optional.ofNullable(sysUserMapper.selectActiveById(userId)).map(AccountUser::from);
    }

    public List<AccountUser> findActiveByIds(Collection<UUID> userIds) {
        if (userIds.isEmpty()) {
            return List.of();
        }
        return sysUserMapper.selectActiveByIds(userIds).stream()
                .map(AccountUser::from)
                .toList();
    }

    public List<AccountUser> findActiveByUsernameOrEmail(String username, String email) {
        return sysUserMapper.selectActiveByUsernameOrEmail(username, email).stream()
                .map(AccountUser::from)
                .toList();
    }

    public Optional<AccountUser> findLoginAccount(String account) {
        List<SysUserEntity> matches = sysUserMapper.selectActiveByUsernameOrEmail(account, account);
        return matches.isEmpty() ? Optional.empty() : Optional.of(AccountUser.from(matches.getFirst()));
    }

    public boolean existsActiveAdminBinding() {
        return sysUserRoleMapper.existsActiveAdminBinding();
    }

    public long countActiveUsers() {
        return sysUserMapper.countActiveUsers();
    }

    public long countActiveFiltered(String keywordPattern, UserStatus status) {
        return sysUserMapper.countActiveFiltered(keywordPattern, status == null ? null : status.name());
    }

    public List<AccountUser> findActiveFilteredPage(String keywordPattern, UserStatus status, int limit, long offset) {
        return sysUserMapper
                .selectActiveFilteredPage(keywordPattern, status == null ? null : status.name(), limit, offset)
                .stream()
                .map(AccountUser::from)
                .toList();
    }

    public Map<LocalDate, Long> countDailyRegistrations(Instant fromInclusive, Instant toExclusive, ZoneId zone) {
        return sysUserMapper
                .selectDailyRegistrations(
                        fromInclusive.atOffset(ZoneOffset.UTC), toExclusive.atOffset(ZoneOffset.UTC), zone.getId())
                .stream()
                .collect(Collectors.toUnmodifiableMap(
                        SysUserMapper.DailyRegistrationRow::statDate, SysUserMapper.DailyRegistrationRow::count));
    }

    public UserStatus findActiveStatusForShare(UUID userId) {
        return sysUserMapper.selectActiveStatusForShare(userId);
    }

    public Map<UUID, UserStatus> findActiveStatusesForShare(Collection<UUID> userIds) {
        return sysUserMapper.selectActiveStatusesForShare(userIds).stream()
                .collect(Collectors.toUnmodifiableMap(
                        SysUserMapper.LockedUserStatusRow::id, SysUserMapper.LockedUserStatusRow::status));
    }

    public AccountUser registerUser(String username, String email, String passwordHash, String nickname) {
        SysUserEntity created = transactionTemplate.execute(status -> {
            SysUserEntity user = SysUserEntity.newUser(username, email, passwordHash, nickname);
            insertUserCheckingConflict(user);

            SysRoleEntity defaultRole = sysRoleMapper.selectOne(
                    Wrappers.<SysRoleEntity>lambdaQuery().eq(SysRoleEntity::getCode, ROLE_USER));
            if (defaultRole == null) {
                throw new IllegalStateException("Built-in role ROLE_USER is missing");
            }
            sysUserRoleMapper.insert(new SysUserRoleEntity(user.getId(), defaultRole.getId()));
            return user;
        });
        return AccountUser.from(created);
    }

    public UUID createBootstrapAdmin(String username, String email, String passwordHash, String nickname) {
        return transactionTemplate.execute(status -> {
            SysUserEntity created = SysUserEntity.newUser(username, email, passwordHash, nickname);
            sysUserMapper.insert(created);
            bindAdminRoleIfMissing(created.getId());
            return created.getId();
        });
    }

    public boolean casUpdatePassword(UUID userId, String expectedOldHash, String newPasswordHash) {
        // CAS：仅当库中哈希仍是本请求校验过的旧哈希时才允许改写，防止并发抢改被后到请求静默覆盖。
        int updated = sysUserMapper.update(
                null,
                Wrappers.<SysUserEntity>lambdaUpdate()
                        .eq(SysUserEntity::getId, userId)
                        .isNull(SysUserEntity::getDeletedAt)
                        .eq(SysUserEntity::getPasswordHash, expectedOldHash)
                        .set(SysUserEntity::getPasswordHash, newPasswordHash)
                        .set(SysUserEntity::getUpdatedAt, Instant.now()));
        return updated > 0;
    }

    public boolean updateProfile(UUID userId, String nickname, String bio) {
        // 定向更新昵称/简介：绝不整行回写，避免覆盖并发分支写入的 status/password_hash 等字段。
        int updated = sysUserMapper.update(
                null,
                Wrappers.<SysUserEntity>lambdaUpdate()
                        .eq(SysUserEntity::getId, userId)
                        .isNull(SysUserEntity::getDeletedAt)
                        .set(SysUserEntity::getNickname, nickname)
                        .set(SysUserEntity::getBio, bio)
                        .set(SysUserEntity::getUpdatedAt, Instant.now()));
        return updated > 0;
    }

    public void updateStatus(UUID operatorId, UUID userId, UserStatus status) {
        if (operatorId.equals(userId)) {
            throw new BusinessException(ErrorCode.ADMIN_SELF_OPERATION_FORBIDDEN);
        }
        transactionTemplate.executeWithoutResult(tx -> {
            lockForMutation(operatorId, userId);
            assertCanMutateTarget(operatorId, userId);
            sysUserMapper.update(
                    null,
                    Wrappers.<SysUserEntity>lambdaUpdate()
                            .eq(SysUserEntity::getId, userId)
                            .isNull(SysUserEntity::getDeletedAt)
                            .set(SysUserEntity::getStatus, status)
                            .set(SysUserEntity::getUpdatedAt, Instant.now()));
        });
    }

    public void resetPassword(UUID operatorId, UUID userId, String passwordHash) {
        transactionTemplate.executeWithoutResult(tx -> {
            lockForMutation(operatorId, userId);
            if (!operatorId.equals(userId)) {
                assertCanMutateTarget(operatorId, userId);
            }
            sysUserMapper.update(
                    null,
                    Wrappers.<SysUserEntity>lambdaUpdate()
                            .eq(SysUserEntity::getId, userId)
                            .isNull(SysUserEntity::getDeletedAt)
                            .set(SysUserEntity::getPasswordHash, passwordHash)
                            .set(SysUserEntity::getUpdatedAt, Instant.now()));
        });
    }

    public void softDeleteUser(UUID operatorId, UUID userId) {
        if (operatorId.equals(userId)) {
            throw new BusinessException(ErrorCode.ADMIN_SELF_OPERATION_FORBIDDEN);
        }
        transactionTemplate.executeWithoutResult(tx -> {
            lockForMutation(operatorId, userId);
            assertCanMutateTarget(operatorId, userId);
            Instant now = Instant.now();
            int updated = sysUserMapper.update(
                    null,
                    Wrappers.<SysUserEntity>lambdaUpdate()
                            .eq(SysUserEntity::getId, userId)
                            .isNull(SysUserEntity::getDeletedAt)
                            .set(SysUserEntity::getDeletedAt, now)
                            .set(SysUserEntity::getUpdatedAt, now));
            if (updated == 0) {
                throw new BusinessException(ErrorCode.USER_NOT_FOUND);
            }
            // 与软删 UPDATE 同事务发布领域事件：回滚时事件监听方已写库的联动数据一并回滚。
            eventPublisher.publishEvent(new UserSoftDeletedEvent(userId));
        });
    }

    public void replaceUserRoles(UUID operatorId, UUID userId, Collection<UUID> roleIds) {
        LinkedHashSet<UUID> uniqueRoleIds = new LinkedHashSet<>(roleIds);
        transactionTemplate.executeWithoutResult(tx -> {
            // 全局锁偏序 sys_role(ORDER BY id) -> sys_user(ORDER BY id)，避免与角色权限管理事务形成跨表 AB-BA 锁环；
            // ROLE_NOT_FOUND 仍留在 lockForMutation 之后抛出，维持操作者/目标账号异常的原有优先级。
            List<SysRoleEntity> newRoles =
                    uniqueRoleIds.isEmpty() ? List.of() : sysRoleMapper.selectByIdsForKeyShare(uniqueRoleIds);
            lockForMutation(operatorId, userId);
            if (newRoles.size() != uniqueRoleIds.size()) {
                throw new BusinessException(ErrorCode.ROLE_NOT_FOUND);
            }
            boolean targetHasAdmin = hasAdminRole(userId);
            boolean newHasAdmin = newRoles.stream().anyMatch(role -> RbacConstants.ROLE_ADMIN.equals(role.getCode()));
            assertCanMutateAdminState(operatorId, userId, targetHasAdmin, newHasAdmin);
            // 全部校验完成后才替换绑定，失败请求不落任何写库痕迹。
            sysUserRoleMapper.delete(
                    Wrappers.<SysUserRoleEntity>lambdaQuery().eq(SysUserRoleEntity::getUserId, userId));
            for (UUID roleId : uniqueRoleIds) {
                sysUserRoleMapper.insert(new SysUserRoleEntity(userId, roleId));
            }
            // 同事务推进 RBAC 版本号：持有旧版本快照的在途请求回写缓存后也会因版本不符被拒。
            sysUserMapper.incrementRbacVersions(List.of(userId));
        });
    }

    private void insertUserCheckingConflict(SysUserEntity user) {
        try {
            sysUserMapper.insert(user);
        } catch (DuplicateKeyException ex) {
            String message = ex.getMessage();
            if (message != null && message.contains("uk_sys_user_username_active")) {
                throw new BusinessException(ErrorCode.USERNAME_ALREADY_EXISTS);
            }
            if (message != null && message.contains("uk_sys_user_email_active")) {
                throw new BusinessException(ErrorCode.EMAIL_ALREADY_EXISTS);
            }
            throw ex;
        }
    }

    private void bindAdminRoleIfMissing(UUID userId) {
        SysRoleEntity adminRole = sysRoleMapper.selectOne(
                Wrappers.<SysRoleEntity>lambdaQuery().eq(SysRoleEntity::getCode, RbacConstants.ROLE_ADMIN));
        if (adminRole == null) {
            throw new IllegalStateException("Built-in role ROLE_ADMIN is missing");
        }
        Long boundCount = sysUserRoleMapper.selectCount(Wrappers.<SysUserRoleEntity>lambdaQuery()
                .eq(SysUserRoleEntity::getUserId, userId)
                .eq(SysUserRoleEntity::getRoleId, adminRole.getId()));
        if (boundCount == 0L) {
            sysUserRoleMapper.insert(new SysUserRoleEntity(userId, adminRole.getId()));
        }
    }

    private void lockForMutation(UUID operatorId, UUID userId) {
        if (operatorId.equals(userId)) {
            requireActiveTargetForUpdate(userId);
            return;
        }
        // 跨账号写操作按 UUID 字符串升序（与 PostgreSQL uuid 序一致）加锁：目标行 FOR UPDATE、操作者行 FOR SHARE，
        // 消除并发互删/互降超管与已撤权操作者的写偏斜且保证锁图无环。
        if (operatorId.toString().compareTo(userId.toString()) < 0) {
            requireActiveOperatorForShare(operatorId);
            requireActiveTargetForUpdate(userId);
        } else {
            requireActiveTargetForUpdate(userId);
            requireActiveOperatorForShare(operatorId);
        }
    }

    private void requireActiveTargetForUpdate(UUID userId) {
        if (sysUserMapper.selectActiveIdForUpdate(userId) == null) {
            throw new BusinessException(ErrorCode.USER_NOT_FOUND);
        }
    }

    private void requireActiveOperatorForShare(UUID operatorId) {
        UserStatus operatorStatus = sysUserMapper.selectActiveStatusForShare(operatorId);
        if (operatorStatus == null) {
            throw new BusinessException(ErrorCode.SESSION_EXPIRED);
        }
        if (operatorStatus == UserStatus.BANNED) {
            throw new BusinessException(ErrorCode.ACCOUNT_BANNED);
        }
    }

    private void assertCanMutateTarget(UUID operatorId, UUID userId) {
        if (hasAdminRole(userId) && !hasAdminRole(operatorId)) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
    }

    private void assertCanMutateAdminState(UUID operatorId, UUID userId, boolean targetHasAdmin, boolean newHasAdmin) {
        if (!targetHasAdmin && !newHasAdmin) {
            return;
        }
        if (operatorId.equals(userId)) {
            if (targetHasAdmin && !newHasAdmin) {
                throw new BusinessException(ErrorCode.ADMIN_SELF_OPERATION_FORBIDDEN);
            }
            if (!targetHasAdmin) {
                throw new BusinessException(ErrorCode.FORBIDDEN);
            }
            return;
        }
        if (!hasAdminRole(operatorId)) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
    }

    private boolean hasAdminRole(UUID userId) {
        return sysUserRoleMapper.existsRoleCodeByUserId(userId, RbacConstants.ROLE_ADMIN);
    }
}
