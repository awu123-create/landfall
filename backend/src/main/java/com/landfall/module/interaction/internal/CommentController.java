package com.landfall.module.interaction.internal;

import com.landfall.common.api.ApiResponse;
import com.landfall.common.openapi.OpenApiConfig;
import com.landfall.module.auth.AuthContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "interaction", description = "作品评论")
@RestController
@RequestMapping("/api/v1")
class CommentController {

    private final PostCommentService postCommentService;
    private final AuthContext authContext;

    CommentController(PostCommentService postCommentService, AuthContext authContext) {
        this.postCommentService = postCommentService;
        this.authContext = authContext;
    }

    @Operation(summary = "发表评论或回复（传 parentId 表示回复，最多两级）")
    @SecurityRequirement(name = OpenApiConfig.BEARER_SCHEME_NAME)
    @PostMapping("/posts/{postId}/comments")
    ApiResponse<CommentItemResp> createComment(@PathVariable UUID postId, @Valid @RequestBody CreateCommentReq req) {
        return ApiResponse.ok(postCommentService.create(authContext.requireUserId(), postId, req));
    }

    @Operation(summary = "删除评论（作者本人或管理员）")
    @SecurityRequirement(name = OpenApiConfig.BEARER_SCHEME_NAME)
    @DeleteMapping("/comments/{commentId}")
    ApiResponse<Void> deleteComment(@PathVariable UUID commentId) {
        boolean isAdmin = authContext.hasPermission("admin:access");
        postCommentService.delete(authContext.requireUserId(), commentId, isAdmin);
        return ApiResponse.ok();
    }
}
