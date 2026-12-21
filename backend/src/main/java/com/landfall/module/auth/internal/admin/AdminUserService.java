package com.landfall.module.auth.internal.admin;

import cn.dev33.satoken.stp.StpUtil;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.common.api.PageQuery;
import com.landfall.common.api.PageResult;
import com.landfall.common.api.PaginationProperties;
import com.landfall.common.persistence.SqlPatterns;
import com.landfall.module.auth.UserSoftDeletedEvent;
import com.landfall.module.auth.internal.authorization.AuthRbacCache;
import com.landfall.module.auth.internal.authorization.RbacConstants;
import com.landfall.module.auth.internal.authorization.SysRoleEntity;
import com.landfall.module.auth.internal.authorization.SysRoleMapper;
import com.landfall.module.auth.internal.authorization.SysUserRoleEntity;
import com.landfall.module.auth.internal.authorization.SysUserRoleMapper;
import com.landfall.module.auth.internal.identity.SysUserEntity;
import com.landfall.module.auth.internal.identity.SysUserMapper;
import com.landfall.module.auth.internal.identity.UserStatus;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class AdminUserService {

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final int TEMP_PASSWORD_LENGTH = 12;
    private static final String TEMP_PASSWORD_ALPHABET =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";

    private final SysUserMapper sysUserMapper;
    private final SysUserRoleMapper sysUserRoleMapper;
    private final SysRoleMapper sysRoleMapper;
    private final PasswordEncoder passwordEncoder;
    private final AuthRbacCache authRbacCache;
    private final PaginationProperties paginationProperties;
    private final TransactionTemplate transactionTemplate;
    private final ApplicationEventPublisher eventPublisher;

    AdminUserService(
            SysUserMapper sysUserMapper,
            SysUserRoleMapper sysUserRoleMapper,
            SysRoleMapper sysRoleMapper,
            PasswordEncoder passwordEncoder,
            AuthRbacCache authRbacCache,
            PaginationProperties paginationProperties,
            TransactionTemplate transactionTemplate,
            ApplicationEventPublisher eventPublisher) {
        this.sysUserMapper = sysUserMapper;
        this.sysUserRoleMapper = sysUserRoleMapper;
        this.sysRoleMapper = sysRoleMapper;
        this.passwordEncoder = passwordEncoder;
        this.authRbacCache = authRbacCache;
        this.paginationProperties = paginationProperties;
        this.transactionTemplate = transactionTemplate;
        this.eventPublisher = eventPublisher;
    }

    PageResult<AdminUserResp> listUsers(String keyword, UserStatus status, Integer page, Integer pageSize) {
        PageQuery query = paginationProperties.resolve(page, pageSize);
        String keywordPattern = SqlPatterns.containsIlike(keyword);
        String statusCode = status == null ? null : status.name();
        long total = sysUserMapper.countActiveFiltered(keywordPattern, statusCode);
        if (total == 0L) {
            return PageResult.of(List.of(), query, total);
        }
        List<SysUserEntity> users =
                sysUserMapper.selectActiveFilteredPage(keywordPattern, statusCode, query.pageSize(), query.offset());
        if (users.isEmpty()) {
            return PageResult.of(List.of(), query, total);
        }
        // 最多 3 条 SQL（count + page + 角色批量 JOIN），内存分组组装，杜绝 N+1。
        Map<UUID, List<AdminUserRoleResp>> rolesByUser = new HashMap<>();
        for (SysUserRoleMapper.UserRoleBindingRow row : sysUserRoleMapper.selectRoleBindingsByUserIds(
                users.stream().map(SysUserEntity::getId).toList())) {
            rolesByUser
                    .computeIfAbsent(row.userId(), key -> new ArrayList<>())
                    .add(new AdminUserRoleResp(row.roleId(), row.roleCode(), row.roleName()));
        }
        List<AdminUserResp> items = users.stream()
                .map(user -> AdminUserResp.from(user, rolesByUser.getOrDefault(user.getId(), List.of())))
                .toList();
        return PageResult.of(items, query, total);
    }

    void updateStatus(UUID operatorId, UUID userId, UpdateUserStatusReq req) {
        if (operatorId.equals(userId)) {
            throw new BusinessException(ErrorCode.ADMIN_SELF_OPERATION_FORBIDDEN);
        }
        transactionTemplate.executeWithoutResult(status -> {
            lockForMutation(operatorId, userId);
            assertCanMutateTarget(operatorId, userId);
            sysUserMapper.update(
                    null,
                    Wrappers.<SysUserEntity>lambdaUpdate()
                            .eq(SysUserEntity::getId, userId)
                            .isNull(SysUserEntity::getDeletedAt)
                            .set(SysUserEntity::getStatus, req.status())
                            .set(SysUserEntity::getUpdatedAt, Instant.now()));
        });
        // 仅封禁产生踢下线与缓存副作用；副作用在事务提交成功后执行，异常继续上抛。
        if (req.status() == UserStatus.BANNED) {
            invalidateSession(userId);
        }
    }

    ResetPasswordResp resetPassword(UUID operatorId, UUID userId) {
        // BCrypt 计算留在事务外，避免慢哈希占用 DB 行锁；允许管理员对自己重置。
        String tempPassword = generateTemporaryPassword();
        String passwordHash = passwordEncoder.encode(tempPassword);
        transactionTemplate.executeWithoutResult(status -> {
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
        invalidateSession(userId);
        return new ResetPasswordResp(tempPassword);
    }

    void deleteUser(UUID operatorId, UUID userId) {
        if (operatorId.equals(userId)) {
            throw new BusinessException(ErrorCode.ADMIN_SELF_OPERATION_FORBIDDEN);
        }
        transactionTemplate.executeWithoutResult(status -> {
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
        // 逻辑软删：不物理删行、不清 sys_user_role，仅全端踢下线并清缓存。
        invalidateSession(userId);
    }

    void replaceRoles(UUID operatorId, UUID userId, ReplaceUserRolesReq req) {
        LinkedHashSet<UUID> uniqueRoleIds = new LinkedHashSet<>(req.roleIds());
        transactionTemplate.executeWithoutResult(status -> {
            // 全局锁偏序 sys_role(ORDER BY id) -> sys_user(ORDER BY id)，避免与 AdminRbacService 形成跨表 AB-BA 锁环；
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
        // 角色覆盖仅清权限缓存，不踢下线，在线会话下一次鉴权重载新角色。
        authRbacCache.evict(userId);
    }

    static String generateTemporaryPassword() {
        // 拒绝采样：整串重新生成直到同时覆盖大写、小写与数字，避免削弱熵的组合修补。
        while (true) {
            StringBuilder candidate = new StringBuilder(TEMP_PASSWORD_LENGTH);
            boolean hasUpper = false;
            boolean hasLower = false;
            boolean hasDigit = false;
            for (int i = 0; i < TEMP_PASSWORD_LENGTH; i++) {
                char next = TEMP_PASSWORD_ALPHABET.charAt(SECURE_RANDOM.nextInt(TEMP_PASSWORD_ALPHABET.length()));
                candidate.append(next);
                if (Character.isUpperCase(next)) {
                    hasUpper = true;
                } else if (Character.isLowerCase(next)) {
                    hasLower = true;
                } else {
                    hasDigit = true;
                }
            }
            if (hasUpper && hasLower && hasDigit) {
                return candidate.toString();
            }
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

    private void invalidateSession(UUID userId) {
        StpUtil.logout(userId.toString());
        authRbacCache.evict(userId);
    }
}
