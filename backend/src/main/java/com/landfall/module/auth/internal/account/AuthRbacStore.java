package com.landfall.module.auth.internal.account;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * RBAC 角色、权限与绑定关系的领域存储组件：封装事务边界、锁序与 rbac_version 递增细节。
 */
@Component
public class AuthRbacStore {

    private static final Set<String> ADMIN_CORE_PERMISSION_CODES =
            Set.of(RbacConstants.PERMISSION_ADMIN_ACCESS, RbacConstants.PERMISSION_ADMIN_ROLE_MANAGE);

    private final SysRoleMapper sysRoleMapper;
    private final SysPermissionMapper sysPermissionMapper;
    private final SysRolePermissionMapper sysRolePermissionMapper;
    private final SysUserRoleMapper sysUserRoleMapper;
    private final SysUserMapper sysUserMapper;
    private final TransactionTemplate transactionTemplate;

    AuthRbacStore(
            SysRoleMapper sysRoleMapper,
            SysPermissionMapper sysPermissionMapper,
            SysRolePermissionMapper sysRolePermissionMapper,
            SysUserRoleMapper sysUserRoleMapper,
            SysUserMapper sysUserMapper,
            TransactionTemplate transactionTemplate) {
        this.sysRoleMapper = sysRoleMapper;
        this.sysPermissionMapper = sysPermissionMapper;
        this.sysRolePermissionMapper = sysRolePermissionMapper;
        this.sysUserRoleMapper = sysUserRoleMapper;
        this.sysUserMapper = sysUserMapper;
        this.transactionTemplate = transactionTemplate;
    }

    public List<AccountPermission> listPermissions() {
        return sysPermissionMapper.selectList(null).stream()
                .map(AccountPermission::from)
                .toList();
    }

    public List<RoleWithPermissions> listRoles() {
        List<SysRoleEntity> roles = sysRoleMapper.selectList(Wrappers.<SysRoleEntity>lambdaQuery()
                .orderByAsc(SysRoleEntity::getCreatedAt)
                .orderByAsc(SysRoleEntity::getId));
        return assembleRoles(roles);
    }

    public AccountRole createRole(String code, String name, String description) {
        SysRoleEntity role = SysRoleEntity.newCustomRole(code, name, description, nowMicros());
        try {
            sysRoleMapper.insert(role);
        } catch (DuplicateKeyException ex) {
            throw new BusinessException(ErrorCode.ROLE_CODE_ALREADY_EXISTS);
        }
        return AccountRole.from(role);
    }

    public RoleWithPermissions updateRole(UUID roleId, String name, String description) {
        return transactionTemplate.execute(tx -> {
            SysRoleEntity locked = requireRoleForUpdate(roleId);
            Instant now = nowMicros();
            sysRoleMapper.update(
                    null,
                    Wrappers.<SysRoleEntity>lambdaUpdate()
                            .eq(SysRoleEntity::getId, roleId)
                            .set(SysRoleEntity::getName, name)
                            .set(SysRoleEntity::getDescription, description)
                            .set(SysRoleEntity::getUpdatedAt, now));
            locked.updateMetadata(name, description, now);
            return assembleRoles(List.of(locked)).getFirst();
        });
    }

    public List<UUID> deleteRole(UUID roleId) {
        return transactionTemplate.execute(tx -> {
            SysRoleEntity locked = requireRoleForUpdate(roleId);
            if (Boolean.TRUE.equals(locked.getBuiltin())) {
                throw new BusinessException(ErrorCode.BUILTIN_ROLE_DELETE_FORBIDDEN);
            }
            List<UUID> userIds = sysUserRoleMapper.selectUserIdsByRoleId(roleId);
            // 级联清理绑定前同事务推进受影响用户的 RBAC 版本号，防旧权限快照复活。
            if (!userIds.isEmpty()) {
                sysUserMapper.incrementRbacVersions(userIds);
            }
            // sys_user_role / sys_role_permission 由数据库外键级联清理。
            sysRoleMapper.deleteById(roleId);
            return userIds;
        });
    }

    public RolePermissionUpdate replaceRolePermissions(UUID roleId, Collection<UUID> permissionIds) {
        LinkedHashSet<UUID> uniqueIds = new LinkedHashSet<>(permissionIds);
        return transactionTemplate.execute(tx -> {
            SysRoleEntity locked = requireRoleForUpdate(roleId);
            List<SysPermissionEntity> permissions = uniqueIds.isEmpty()
                    ? List.of()
                    : sysPermissionMapper.selectList(
                            Wrappers.<SysPermissionEntity>lambdaQuery().in(SysPermissionEntity::getId, uniqueIds));
            if (permissions.size() != uniqueIds.size()) {
                // 校验通过前绝不删除旧绑定。
                throw new BusinessException(ErrorCode.INVALID_PERMISSION_IDS);
            }
            if (Boolean.TRUE.equals(locked.getBuiltin())
                    && RbacConstants.ROLE_ADMIN.equals(locked.getCode())
                    && !permissions.stream()
                            .map(SysPermissionEntity::getCode)
                            .collect(Collectors.toSet())
                            .containsAll(ADMIN_CORE_PERMISSION_CODES)) {
                throw new BusinessException(ErrorCode.ADMIN_CORE_PERMISSION_REQUIRED);
            }
            List<UUID> affectedUserIds = sysUserRoleMapper.selectUserIdsByRoleId(roleId);
            // 同事务推进受影响用户的 RBAC 版本号，防旧权限快照复活。
            if (!affectedUserIds.isEmpty()) {
                sysUserMapper.incrementRbacVersions(affectedUserIds);
            }
            sysRolePermissionMapper.delete(
                    Wrappers.<SysRolePermissionEntity>lambdaQuery().eq(SysRolePermissionEntity::getRoleId, roleId));
            for (UUID permissionId : uniqueIds) {
                sysRolePermissionMapper.insert(new SysRolePermissionEntity(roleId, permissionId));
            }
            Instant now = nowMicros();
            sysRoleMapper.update(
                    null,
                    Wrappers.<SysRoleEntity>lambdaUpdate()
                            .eq(SysRoleEntity::getId, roleId)
                            .set(SysRoleEntity::getUpdatedAt, now));
            locked.touch(now);
            return new RolePermissionUpdate(
                    new RoleWithPermissions(
                            AccountRole.from(locked),
                            permissions.stream().map(AccountPermission::from).toList()),
                    affectedUserIds);
        });
    }

    public List<RoleBinding> findRoleBindingsByUserIds(Collection<UUID> userIds) {
        return sysUserRoleMapper.selectRoleBindingsByUserIds(userIds).stream()
                .map(row -> new RoleBinding(row.userId(), row.roleId(), row.roleCode(), row.roleName()))
                .toList();
    }

    public List<UserRolePermissionRow> findRolePermissionsByUserId(UUID userId) {
        return sysUserRoleMapper.selectRolePermissionsByUserId(userId).stream()
                .map(row -> new UserRolePermissionRow(row.roleCode(), row.permissionCode()))
                .toList();
    }

    public boolean existsRoleCodeByUserId(UUID userId, String roleCode) {
        return sysUserRoleMapper.existsRoleCodeByUserId(userId, roleCode);
    }

    private List<RoleWithPermissions> assembleRoles(List<SysRoleEntity> roles) {
        if (roles.isEmpty()) {
            return List.of();
        }
        List<SysRolePermissionEntity> bindings =
                sysRolePermissionMapper.selectList(Wrappers.<SysRolePermissionEntity>lambdaQuery()
                        .in(
                                SysRolePermissionEntity::getRoleId,
                                roles.stream().map(SysRoleEntity::getId).toList()));
        if (bindings.isEmpty()) {
            return roles.stream()
                    .map(role -> new RoleWithPermissions(AccountRole.from(role), List.of()))
                    .toList();
        }
        Set<UUID> allPermissionIds = bindings.stream()
                .map(SysRolePermissionEntity::getPermissionId)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        Map<UUID, SysPermissionEntity> permissionsById = sysPermissionMapper
                .selectList(
                        Wrappers.<SysPermissionEntity>lambdaQuery().in(SysPermissionEntity::getId, allPermissionIds))
                .stream()
                .collect(Collectors.toMap(SysPermissionEntity::getId, Function.identity()));
        Map<UUID, List<SysPermissionEntity>> permissionsByRoleId = new HashMap<>();
        for (SysRolePermissionEntity binding : bindings) {
            SysPermissionEntity permission = permissionsById.get(binding.getPermissionId());
            if (permission == null) {
                throw new IllegalStateException("Missing permission row: " + binding.getPermissionId());
            }
            permissionsByRoleId
                    .computeIfAbsent(binding.getRoleId(), key -> new ArrayList<>())
                    .add(permission);
        }
        return roles.stream()
                .map(role -> new RoleWithPermissions(
                        AccountRole.from(role),
                        permissionsByRoleId.getOrDefault(role.getId(), List.of()).stream()
                                .map(AccountPermission::from)
                                .toList()))
                .toList();
    }

    private SysRoleEntity requireRoleForUpdate(UUID roleId) {
        SysRoleEntity locked = sysRoleMapper.selectByIdForUpdate(roleId);
        if (locked == null) {
            throw new BusinessException(ErrorCode.ROLE_NOT_FOUND);
        }
        return locked;
    }

    private static Instant nowMicros() {
        // 对齐 PostgreSQL TIMESTAMPTZ 微秒精度，避免内存响应与回查值出现纳秒尾差。
        return Instant.now().truncatedTo(ChronoUnit.MICROS);
    }
}
