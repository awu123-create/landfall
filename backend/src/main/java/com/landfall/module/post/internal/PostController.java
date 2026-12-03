package com.landfall.module.post.internal;

import com.landfall.common.api.ApiResponse;
import com.landfall.common.openapi.OpenApiConfig;
import com.landfall.module.auth.AuthContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.UUID;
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
        // 调用 Service 获取生成的 UUID
        UUID postId = postCommandService.createTextPost(authContext.requireUserId(), req);
        
        // 返回 DTO，因为我们本周只做纯文本，所以 contentType 固定传 "TEXT"
        return ApiResponse.ok(new PostResp(postId, "TEXT"));
    }
}
