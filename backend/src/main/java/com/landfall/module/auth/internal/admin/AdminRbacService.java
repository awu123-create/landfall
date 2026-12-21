package com.landfall.module.auth.internal.admin;

import com.landfall.module.auth.internal.account.AccountPermission;
import com.landfall.module.auth.internal.account.AccountRole;
import com.landfall.module.auth.internal.account.AuthRbacStore;
import com.landfall.module.auth.internal.account.RbacCache;
import com.landfall.module.auth.internal.account.RolePermissionUpdate;
import com.landfall.module.auth.internal.account.RoleWithPermissions;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
class AdminRbacService {

    static final Comparator<AccountPermission> PERMISSION_ORDER =
            Comparator.comparingInt(AccountPermission::sortOrder).thenComparing(AccountPermission::id);

    private final AuthRbacStore authRbacStore;
    private final RbacCache rbacCache;

    AdminRbacService(AuthRbacStore authRbacStore, RbacCache rbacCache) {
        this.authRbacStore = authRbacStore;
        this.rbacCache = rbacCache;
    }

    List<PermissionTreeNodeResp> getPermissionTree() {
        return buildPermissionTree(authRbacStore.listPermissions());
    }

    static List<PermissionTreeNodeResp> buildPermissionTree(List<AccountPermission> permissions) {
        if (permissions.isEmpty()) {
            return List.of();
        }
        List<AccountPermission> sorted =
                permissions.stream().sorted(PERMISSION_ORDER).toList();
        Map<UUID, List<AccountPermission>> childrenByParent = new HashMap<>();
        for (AccountPermission permission : sorted) {
            childrenByParent
                    .computeIfAbsent(permission.parentId(), key -> new ArrayList<>())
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
        return assembleRoles(authRbacStore.listRoles());
    }

    AdminRoleResp createRole(CreateRoleReq req) {
        AccountRole role = authRbacStore.createRole(req.code(), req.name(), req.description());
        return AdminRoleResp.from(role, List.of());
    }

    AdminRoleResp updateRole(UUID roleId, UpdateRoleReq req) {
        return AdminRoleResp.from(authRbacStore.updateRole(roleId, req.name(), req.description()));
    }

    void deleteRole(UUID roleId) {
        List<UUID> affectedUserIds = authRbacStore.deleteRole(roleId);
        // 事务提交返回后失效关联用户缓存；Redis 故障继续向上抛，绝不吞异常。
        rbacCache.evictAll(affectedUserIds);
    }

    AdminRoleResp replaceRolePermissions(UUID roleId, ReplaceRolePermissionsReq req) {
        RolePermissionUpdate result = authRbacStore.replaceRolePermissions(roleId, req.permissionIds());
        // 事务提交返回后失效关联用户缓存；Redis 故障继续向上抛，绝不吞异常。
        rbacCache.evictAll(result.affectedUserIds());
        return AdminRoleResp.from(result.role());
    }

    private List<AdminRoleResp> assembleRoles(List<RoleWithPermissions> roles) {
        if (roles.isEmpty()) {
            return List.of();
        }
        return roles.stream().map(AdminRoleResp::from).toList();
    }

    private static List<PermissionTreeNodeResp> assembleChildren(
            UUID parentId, Map<UUID, List<AccountPermission>> childrenByParent, Set<UUID> emittedIds) {
        List<AccountPermission> children = childrenByParent.getOrDefault(parentId, List.of());
        List<PermissionTreeNodeResp> result = new ArrayList<>(children.size());
        for (AccountPermission child : children) {
            if (!emittedIds.add(child.id())) {
                throw new IllegalStateException("Duplicate or cyclic permission node: " + child.id());
            }
            result.add(new PermissionTreeNodeResp(
                    child.id(),
                    child.code(),
                    child.name(),
                    child.sortOrder(),
                    assembleChildren(child.id(), childrenByParent, emittedIds)));
        }
        return List.copyOf(result);
    }
}
