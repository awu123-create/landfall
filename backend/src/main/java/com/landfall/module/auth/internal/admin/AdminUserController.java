package com.landfall.module.auth.internal.admin;

import cn.dev33.satoken.annotation.SaCheckPermission;
import com.landfall.common.api.ApiResponse;
import com.landfall.common.api.PageResult;
import com.landfall.common.openapi.OpenApiConfig;
import com.landfall.module.auth.AuthContext;
import com.landfall.module.auth.internal.authorization.RbacConstants;
import com.landfall.module.auth.internal.identity.UserStatus;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "admin-users", description = "管理后台用户管理")
@SecurityRequirement(name = OpenApiConfig.BEARER_SCHEME_NAME)
@SaCheckPermission(RbacConstants.PERMISSION_ADMIN_USER_MANAGE)
@RestController
@RequestMapping("/api/v1/admin/users")
class AdminUserController {

    private final AdminUserService adminUserService;
    private final AuthContext authContext;

    AdminUserController(AdminUserService adminUserService, AuthContext authContext) {
        this.adminUserService = adminUserService;
        this.authContext = authContext;
    }

    @Operation(summary = "分页查询管理后台用户列表")
    @GetMapping
    ApiResponse<PageResult<AdminUserResp>> listUsers(
            @Parameter(description = "按用户名、邮箱或昵称模糊搜索") @RequestParam(required = false) String keyword,
            @Parameter(description = "按账号状态过滤：NORMAL / BANNED") @RequestParam(required = false) UserStatus status,
            @Parameter(description = "页码，从 1 起算") @RequestParam(required = false) Integer page,
            @Parameter(description = "每页条数") @RequestParam(required = false) Integer pageSize) {
        return ApiResponse.ok(adminUserService.listUsers(keyword, status, page, pageSize));
    }

    @Operation(summary = "封禁或解封用户账号")
    @PutMapping("/{userId}/status")
    ApiResponse<Void> updateUserStatus(@PathVariable UUID userId, @Valid @RequestBody UpdateUserStatusReq req) {
        adminUserService.updateStatus(authContext.requireUserId(), userId, req);
        return ApiResponse.ok();
    }

    @Operation(summary = "重置用户密码并全端踢下线")
    @PostMapping("/{userId}/reset-password")
    ApiResponse<ResetPasswordResp> resetUserPassword(@PathVariable UUID userId) {
        return ApiResponse.ok(adminUserService.resetPassword(authContext.requireUserId(), userId));
    }

    @Operation(summary = "软删除用户账号并全端踢下线")
    @DeleteMapping("/{userId}")
    ApiResponse<Void> deleteUser(@PathVariable UUID userId) {
        adminUserService.deleteUser(authContext.requireUserId(), userId);
        return ApiResponse.ok();
    }

    @Operation(summary = "全量覆盖用户绑定的角色集合")
    @PutMapping("/{userId}/roles")
    ApiResponse<Void> replaceUserRoles(@PathVariable UUID userId, @Valid @RequestBody ReplaceUserRolesReq req) {
        adminUserService.replaceRoles(authContext.requireUserId(), userId, req);
        return ApiResponse.ok();
    }
}
