package com.landfall.module.auth.internal.authorization;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.module.auth.internal.identity.SysUserMapper;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class AdminRbacService {

    static final Comparator<SysPermissionEntity> PERMISSION_ORDER =
            Comparator.comparingInt(SysPermissionEntity::getSortOrder).thenComparing(SysPermissionEntity::getId);

    private static final Set<String> ADMIN_CORE_PERMISSION_CODES =
            Set.of(RbacConstants.PERMISSION_ADMIN_ACCESS, RbacConstants.PERMISSION_ADMIN_ROLE_MANAGE);

    private final SysRoleMapper sysRoleMapper;
    private final SysPermissionMapper sysPermissionMapper;
    private final SysRolePermissionMapper sysRolePermissionMapper;
    private final SysUserRoleMapper sysUserRoleMapper;
    private final SysUserMapper sysUserMapper;
    private final AuthRbacCache authRbacCache;
    private final TransactionTemplate transactionTemplate;

    AdminRbacService(
            SysRoleMapper sysRoleMapper,
            SysPermissionMapper sysPermissionMapper,
            SysRolePermissionMapper sysRolePermissionMapper,
            SysUserRoleMapper sysUserRoleMapper,
            SysUserMapper sysUserMapper,
            AuthRbacCache authRbacCache,
            TransactionTemplate transactionTemplate) {
        this.sysRoleMapper = sysRoleMapper;
        this.sysPermissionMapper = sysPermissionMapper;
        this.sysRolePermissionMapper = sysRolePermissionMapper;
        this.sysUserRoleMapper = sysUserRoleMapper;
        this.sysUserMapper = sysUserMapper;
        this.authRbacCache = authRbacCache;
        this.transactionTemplate = transactionTemplate;
    }

    List<PermissionTreeNodeResp> getPermissionTree() {
        return buildPermissionTree(sysPermissionMapper.selectList(null));
    }

    static List<PermissionTreeNodeResp> buildPermissionTree(List<SysPermissionEntity> permissions) {
        if (permissions.isEmpty()) {
            return List.of();
        }
        List<SysPermissionEntity> sorted =
                permissions.stream().sorted(PERMISSION_ORDER).toList();
        Map<UUID, List<SysPermissionEntity>> childrenByParent = new HashMap<>();
        for (SysPermissionEntity permission : sorted) {
            childrenByParent
                    .computeIfAbsent(permission.getParentId(), key -> new ArrayList<>())
                    .add(permission);
        }
        Set<UUID> emittedIds = new HashSet<>();
        List<PermissionTreeNodeResp> tree = assembleChildren(null, childrenByParent, emittedIds);
        if (emittedIds.size() != sorted.size()) {
            // 无根环或悬空孤儿节点导致部分节点无法挂到任何根下，静默丢弃会掩盖脏数据，直接暴露。
            throw new IllegalStateException("Permission tree dropped nodes: cycle or orphan detected");
        }
        return tree;
    }

    List<AdminRoleResp> listRoles() {
        List<SysRoleEntity> roles = sysRoleMapper.selectList(Wrappers.<SysRoleEntity>lambdaQuery()
                .orderByAsc(SysRoleEntity::getCreatedAt)
                .orderByAsc(SysRoleEntity::getId));
        return assembleRoles(roles);
    }

    AdminRoleResp createRole(CreateRoleReq req) {
        SysRoleEntity role = SysRoleEntity.newCustomRole(req.code(), req.name(), req.description(), nowMicros());
        try {
            sysRoleMapper.insert(role);
        } catch (DuplicateKeyException ex) {
            throw new BusinessException(ErrorCode.ROLE_CODE_ALREADY_EXISTS);
        }
        return AdminRoleResp.from(role, List.of());
    }

    AdminRoleResp updateRole(UUID roleId, UpdateRoleReq req) {
        return transactionTemplate.execute(status -> {
            SysRoleEntity locked = requireRoleForUpdate(roleId);
            Instant now = nowMicros();
            sysRoleMapper.update(
                    null,
                    Wrappers.<SysRoleEntity>lambdaUpdate()
                            .eq(SysRoleEntity::getId, roleId)
                            .set(SysRoleEntity::getName, req.name())
                            .set(SysRoleEntity::getDescription, req.description())
                            .set(SysRoleEntity::getUpdatedAt, now));
            locked.updateMetadata(req.name(), req.description(), now);
            return assembleRoles(List.of(locked)).getFirst();
        });
    }

    void deleteRole(UUID roleId) {
        List<UUID> affectedUserIds = transactionTemplate.execute(status -> {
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
        // 事务提交返回后失效关联用户缓存；Redis 故障继续向上抛，绝不吞异常。
        authRbacCache.evictAll(affectedUserIds);
    }

    AdminRoleResp replaceRolePermissions(UUID roleId, ReplaceRolePermissionsReq req) {
        LinkedHashSet<UUID> uniqueIds = new LinkedHashSet<>(req.permissionIds());
        PermissionReplacementResult result = transactionTemplate.execute(status -> {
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
            return new PermissionReplacementResult(AdminRoleResp.from(locked, permissions), affectedUserIds);
        });
        // 事务提交返回后失效关联用户缓存；Redis 故障继续向上抛，绝不吞异常。
        authRbacCache.evictAll(result.affectedUserIds());
        return result.response();
    }

    private List<AdminRoleResp> assembleRoles(List<SysRoleEntity> roles) {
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
                    .map(role -> AdminRoleResp.from(role, List.of()))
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
                .map(role -> AdminRoleResp.from(role, permissionsByRoleId.getOrDefault(role.getId(), List.of())))
                .toList();
    }

    private SysRoleEntity requireRoleForUpdate(UUID roleId) {
        SysRoleEntity locked = sysRoleMapper.selectByIdForUpdate(roleId);
        if (locked == null) {
            throw new BusinessException(ErrorCode.ROLE_NOT_FOUND);
        }
        return locked;
    }

    private static List<PermissionTreeNodeResp> assembleChildren(
            UUID parentId, Map<UUID, List<SysPermissionEntity>> childrenByParent, Set<UUID> emittedIds) {
        List<SysPermissionEntity> children = childrenByParent.getOrDefault(parentId, List.of());
        List<PermissionTreeNodeResp> result = new ArrayList<>(children.size());
        for (SysPermissionEntity child : children) {
            if (!emittedIds.add(child.getId())) {
                throw new IllegalStateException("Duplicate or cyclic permission node: " + child.getId());
            }
            result.add(new PermissionTreeNodeResp(
                    child.getId(),
                    child.getCode(),
                    child.getName(),
                    child.getSortOrder(),
                    assembleChildren(child.getId(), childrenByParent, emittedIds)));
        }
        return List.copyOf(result);
    }

    private static Instant nowMicros() {
        // 对齐 PostgreSQL TIMESTAMPTZ 微秒精度，避免内存响应与回查值出现纳秒尾差。
        return Instant.now().truncatedTo(ChronoUnit.MICROS);
    }

    private record PermissionReplacementResult(AdminRoleResp response, List<UUID> affectedUserIds) {}
}
