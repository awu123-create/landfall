package com.landfall.module.interaction.internal.comment;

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

/**
 * 公开评论读取：一级评论分页（含 2 条回复预览），或按 rootId 展开某条一级评论的回复。
 * 游客可读；登录时对本人软隐藏（SHADOW_HIDDEN）与被下架（TAKEDOWN）评论仍可见。
 */
@Tag(name = "interaction", description = "作品互动（点赞、收藏、评分与评论）")
@RestController
@RequestMapping("/api/v1/public/posts")
class PublicCommentController {

    private final PostCommentService postCommentService;
    private final AuthContext authContext;

    PublicCommentController(PostCommentService postCommentService, AuthContext authContext) {
        this.postCommentService = postCommentService;
        this.authContext = authContext;
    }

    @Operation(summary = "评论分页：不传 rootId 取一级评论（带回复预览），传 rootId 展开该评论的回复；sort 支持 LATEST / HOT")
    @GetMapping("/{postId}/comments")
    ApiResponse<PageResult<CommentItemResp>> listComments(
            @PathVariable UUID postId,
            @RequestParam(required = false) UUID rootId,
            @RequestParam(required = false) String sort,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer pageSize) {
        return ApiResponse.ok(postCommentService.list(
                authContext.currentUserId().orElse(null), postId, rootId, sort, page, pageSize));
    }
}
