package com.landfall.module.admin.internal;

import cn.dev33.satoken.annotation.SaCheckPermission;
import com.landfall.common.api.ApiResponse;
import com.landfall.common.api.PageResult;
import com.landfall.common.openapi.OpenApiConfig;
import com.landfall.module.interaction.CommentAdminQuery;
import com.landfall.module.interaction.CommentAdminSummary;
import com.landfall.module.interaction.CommentModerationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理后台评论治理入口：只做 HTTP 参数绑定、OpenAPI 声明与细粒度权限校验，
 * 列表筛选与下架 / 恢复全部委托 {@link CommentModerationService}，不直连 interaction 模块的 internal 实现或表。
 */
@Tag(name = "admin-comments", description = "管理后台评论治理")
@SecurityRequirement(name = OpenApiConfig.BEARER_SCHEME_NAME)
@SaCheckPermission(AdminPermissions.COMMENT_MANAGE)
@RestController
@RequestMapping("/api/v1/admin/comments")
class AdminCommentController {

    private final CommentModerationService commentModerationService;

    AdminCommentController(CommentModerationService commentModerationService) {
        this.commentModerationService = commentModerationService;
    }

    @Operation(summary = "分页查询管理后台评论列表（含已软删记录，隔离私密作品）")
    @GetMapping
    ApiResponse<PageResult<CommentAdminSummary>> listComments(
            @Parameter(description = "按作品 ID 过滤（私密作品直接返回空页）") @RequestParam(required = false) UUID postId,
            @Parameter(description = "按评论状态过滤：NORMAL / SHADOW_HIDDEN / TAKEDOWN / DELETED")
                    @RequestParam(required = false)
                    String status,
            @Parameter(description = "按评论正文关键词模糊搜索") @RequestParam(required = false) String keyword,
            @Parameter(description = "只看被举报过的评论，并按举报次数倒序") @RequestParam(required = false) Boolean reportedOnly,
            @Parameter(description = "页码，从 1 起算") @RequestParam(required = false) Integer page,
            @Parameter(description = "每页条数") @RequestParam(required = false) Integer pageSize) {
        return ApiResponse.ok(commentModerationService.page(
                new CommentAdminQuery(postId, status, keyword, reportedOnly, page, pageSize)));
    }

    @Operation(summary = "下架评论（用户自删的评论不可下架）")
    @PostMapping("/{commentId}/takedown")
    ApiResponse<Void> takedownComment(@PathVariable UUID commentId) {
        commentModerationService.takedown(commentId);
        return ApiResponse.ok();
    }

    @Operation(summary = "恢复被下架评论（用户自删的评论不可恢复）")
    @PostMapping("/{commentId}/restore")
    ApiResponse<Void> restoreComment(@PathVariable UUID commentId) {
        commentModerationService.restore(commentId);
        return ApiResponse.ok();
    }
}
