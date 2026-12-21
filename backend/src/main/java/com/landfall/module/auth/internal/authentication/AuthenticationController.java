package com.landfall.module.auth.internal.authentication;

import com.landfall.common.api.ApiResponse;
import com.landfall.common.openapi.OpenApiConfig;
import com.landfall.module.auth.internal.config.AuthConfig;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "auth", description = "前台认证与会话管理")
@RestController
@RequestMapping("/api/v1/auth")
class AuthenticationController {

    private final AuthenticationService authenticationService;

    AuthenticationController(AuthenticationService authenticationService) {
        this.authenticationService = authenticationService;
    }

    @Operation(summary = "密码登录")
    @PostMapping("/login")
    ApiResponse<LoginResp> login(@Valid @RequestBody LoginReq req) {
        return ApiResponse.ok(authenticationService.login(req));
    }

    @Operation(summary = "单端退出登录")
    @SecurityRequirement(name = OpenApiConfig.BEARER_SCHEME_NAME)
    @PostMapping("/logout")
    ApiResponse<Void> logout() {
        authenticationService.logout(AuthConfig.requireCurrentToken());
        return ApiResponse.ok();
    }
}
