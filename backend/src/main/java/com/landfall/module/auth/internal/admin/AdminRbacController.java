package com.landfall.module.auth.internal.admin;

import cn.dev33.satoken.annotation.SaCheckPermission;
import com.landfall.common.api.ApiResponse;
import com.landfall.common.openapi.OpenApiConfig;
import com.landfall.module.auth.internal.account.RbacConstants;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "admin-rbac", description = "管理后台角色与权限树")
@SecurityRequirement(name = OpenApiConfig.BEARER_SCHEME_NAME)
@SaCheckPermission(RbacConstants.PERMISSION_ADMIN_ROLE_MANAGE)
@RestController
@RequestMapping("/api/v1/admin")
class AdminRbacController {

    private final AdminRbacService adminRbacService;

    AdminRbacController(AdminRbacService adminRbacService) {
        this.adminRbacService = adminRbacService;
    }

    @Operation(summary = "查询管理后台完整权限树")
    @GetMapping("/permissions/tree")
    ApiResponse<List<PermissionTreeNodeResp>> permissionTree() {
        return ApiResponse.ok(adminRbacService.getPermissionTree());
    }

    @Operation(summary = "查询管理后台角色列表及已绑定权限")
    @GetMapping("/roles")
    ApiResponse<List<AdminRoleResp>> listRoles() {
        return ApiResponse.ok(adminRbacService.listRoles());
    }

    @Operation(summary = "创建自定义角色")
    @PostMapping("/roles")
    ApiResponse<AdminRoleResp> createRole(@Valid @RequestBody CreateRoleReq req) {
        return ApiResponse.ok(adminRbacService.createRole(req));
    }

    @Operation(summary = "编辑角色名称与描述")
    @PutMapping("/roles/{roleId}")
    ApiResponse<AdminRoleResp> updateRole(@PathVariable UUID roleId, @Valid @RequestBody UpdateRoleReq req) {
        return ApiResponse.ok(adminRbacService.updateRole(roleId, req));
    }

    @Operation(summary = "删除自定义角色")
    @DeleteMapping("/roles/{roleId}")
    ApiResponse<Void> deleteRole(@PathVariable UUID roleId) {
        adminRbacService.deleteRole(roleId);
        return ApiResponse.ok();
    }

    @Operation(summary = "全量覆盖角色绑定的权限集合")
    @PutMapping("/roles/{roleId}/permissions")
    ApiResponse<AdminRoleResp> replaceRolePermissions(
            @PathVariable UUID roleId, @Valid @RequestBody ReplaceRolePermissionsReq req) {
        return ApiResponse.ok(adminRbacService.replaceRolePermissions(roleId, req));
    }
}
