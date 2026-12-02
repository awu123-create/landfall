package com.landfall.module.social.internal;

import com.landfall.common.api.ApiResponse;
import com.landfall.common.api.PageResult;
import com.landfall.module.auth.AuthContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "social", description = "社交关注关系与用户主页")
@RestController
@RequestMapping("/api/v1/public/users")
class ProfileController {

    private final ProfileQueryService profileQueryService;
    private final AuthContext authContext;

    ProfileController(ProfileQueryService profileQueryService, AuthContext authContext) {
        this.profileQueryService = profileQueryService;
        this.authContext = authContext;
    }

    @Operation(summary = "公开个人主页聚合（游客可读，登录时叠加当前访问者关注状态）")
    @GetMapping("/{userId}/profile")
    ApiResponse<UserProfileResp> profile(@PathVariable UUID userId) {
        return ApiResponse.ok(profileQueryService.profile(userId, currentViewerId()));
    }

    @Operation(summary = "粉丝分页列表（关注该用户的人）")
    @GetMapping("/{userId}/followers")
    ApiResponse<PageResult<UserSummaryResp>> followers(
            @PathVariable UUID userId,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer pageSize) {
        return ApiResponse.ok(profileQueryService.followers(userId, currentViewerId(), page, pageSize));
    }

    @Operation(summary = "关注分页列表（该用户关注的人）")
    @GetMapping("/{userId}/following")
    ApiResponse<PageResult<UserSummaryResp>> following(
            @PathVariable UUID userId,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer pageSize) {
        return ApiResponse.ok(profileQueryService.following(userId, currentViewerId(), page, pageSize));
    }

    private UUID currentViewerId() {
        return authContext.currentUserId().orElse(null);
    }
}
