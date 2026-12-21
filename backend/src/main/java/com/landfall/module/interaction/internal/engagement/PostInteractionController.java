package com.landfall.module.interaction.internal.engagement;

import com.landfall.common.api.ApiResponse;
import com.landfall.common.openapi.OpenApiConfig;
import com.landfall.module.auth.AuthContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.UUID;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "interaction", description = "作品互动（点赞、收藏、评分与评论）")
@RestController
@RequestMapping("/api/v1/posts")
class PostInteractionController {

    private final PostInteractionService postInteractionService;
    private final AuthContext authContext;

    PostInteractionController(PostInteractionService postInteractionService, AuthContext authContext) {
        this.postInteractionService = postInteractionService;
        this.authContext = authContext;
    }

    @Operation(summary = "点赞作品（幂等，重复点赞不重复计数）")
    @SecurityRequirement(name = OpenApiConfig.BEARER_SCHEME_NAME)
    @PostMapping("/{postId}/likes")
    ApiResponse<PostInteractionStateResp> like(@PathVariable UUID postId) {
        return ApiResponse.ok(postInteractionService.like(authContext.requireUserId(), postId));
    }

    @Operation(summary = "取消点赞（幂等，未点赞时同样返回成功）")
    @SecurityRequirement(name = OpenApiConfig.BEARER_SCHEME_NAME)
    @DeleteMapping("/{postId}/likes")
    ApiResponse<PostInteractionStateResp> unlike(@PathVariable UUID postId) {
        return ApiResponse.ok(postInteractionService.unlike(authContext.requireUserId(), postId));
    }

    @Operation(summary = "收藏作品（幂等，重复收藏不重复计数）")
    @SecurityRequirement(name = OpenApiConfig.BEARER_SCHEME_NAME)
    @PostMapping("/{postId}/collects")
    ApiResponse<PostInteractionStateResp> collect(@PathVariable UUID postId) {
        return ApiResponse.ok(postInteractionService.collect(authContext.requireUserId(), postId));
    }

    @Operation(summary = "取消收藏（幂等，未收藏时同样返回成功）")
    @SecurityRequirement(name = OpenApiConfig.BEARER_SCHEME_NAME)
    @DeleteMapping("/{postId}/collects")
    ApiResponse<PostInteractionStateResp> uncollect(@PathVariable UUID postId) {
        return ApiResponse.ok(postInteractionService.uncollect(authContext.requireUserId(), postId));
    }
}
