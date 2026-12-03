package com.landfall.module.post.internal;

import com.landfall.common.api.ApiResponse;
import com.landfall.common.openapi.OpenApiConfig;
import com.landfall.module.auth.AuthContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "post", description = "作品发布")
@RestController
@RequestMapping("/api/v1/posts")
class PostController {

    private final PostCommandService postCommandService;
    private final AuthContext authContext;

    PostController(PostCommandService postCommandService, AuthContext authContext) {
        this.postCommandService = postCommandService;
        this.authContext = authContext;
    }

    @Operation(summary = "发布纯文本作品")
    @SecurityRequirement(name = OpenApiConfig.BEARER_SCHEME_NAME)
    @PostMapping
    ApiResponse<PostResp> createPost(@Valid @RequestBody CreatePostReq req) {
        return ApiResponse.ok(new PostResp(postCommandService.createTextPost(authContext.requireUserId(), req)));
    }
}
