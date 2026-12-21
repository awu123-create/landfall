package com.landfall.module.interaction.internal.comment;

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

@Tag(name = "interaction", description = "作品互动（点赞、收藏、评分与评论）")
@RestController
@RequestMapping("/api/v1")
class CommentController {

    private final PostCommentService postCommentService;
    private final CommentEngagementService commentEngagementService;
    private final AuthContext authContext;

    CommentController(
            PostCommentService postCommentService,
            CommentEngagementService commentEngagementService,
            AuthContext authContext) {
        this.postCommentService = postCommentService;
        this.commentEngagementService = commentEngagementService;
        this.authContext = authContext;
    }

    @Operation(summary = "发表评论或回复（传 parentId 表示回复，最多两级）")
    @SecurityRequirement(name = OpenApiConfig.BEARER_SCHEME_NAME)
    @PostMapping("/posts/{postId}/comments")
    ApiResponse<CommentItemResp> createComment(@PathVariable UUID postId, @Valid @RequestBody CreateCommentReq req) {
        return ApiResponse.ok(postCommentService.create(authContext.requireUserId(), postId, req));
    }

    @Operation(summary = "删除评论（仅评论作者本人）")
    @SecurityRequirement(name = OpenApiConfig.BEARER_SCHEME_NAME)
    @DeleteMapping("/comments/{commentId}")
    ApiResponse<Void> deleteComment(@PathVariable UUID commentId) {
        postCommentService.delete(authContext.requireUserId(), commentId);
        return ApiResponse.ok();
    }

    @Operation(summary = "点赞评论（幂等，重复点赞不重复计数）")
    @SecurityRequirement(name = OpenApiConfig.BEARER_SCHEME_NAME)
    @PostMapping("/comments/{commentId}/likes")
    ApiResponse<CommentLikeStateResp> likeComment(@PathVariable UUID commentId) {
        return ApiResponse.ok(commentEngagementService.like(authContext.requireUserId(), commentId));
    }

    @Operation(summary = "取消点赞评论（幂等，未点赞时同样返回成功）")
    @SecurityRequirement(name = OpenApiConfig.BEARER_SCHEME_NAME)
    @DeleteMapping("/comments/{commentId}/likes")
    ApiResponse<CommentLikeStateResp> unlikeComment(@PathVariable UUID commentId) {
        return ApiResponse.ok(commentEngagementService.unlike(authContext.requireUserId(), commentId));
    }

    @Operation(summary = "举报评论（同一用户对同一评论只记一次，不能举报自己的评论）")
    @SecurityRequirement(name = OpenApiConfig.BEARER_SCHEME_NAME)
    @PostMapping("/comments/{commentId}/reports")
    ApiResponse<Void> reportComment(@PathVariable UUID commentId, @Valid @RequestBody ReportCommentReq req) {
        commentEngagementService.report(authContext.requireUserId(), commentId, req.reason());
        return ApiResponse.ok();
    }
}
