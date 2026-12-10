package com.landfall.module.admin.internal;

import cn.dev33.satoken.annotation.SaCheckPermission;
import com.landfall.common.api.ApiResponse;
import com.landfall.common.api.PageResult;
import com.landfall.common.openapi.OpenApiConfig;
import com.landfall.module.post.PostAdminQuery;
import com.landfall.module.post.PostAdminSummary;
import com.landfall.module.post.PostModerationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.UUID;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理后台作品治理入口：只做 HTTP 参数绑定、OpenAPI 声明与细粒度权限校验，
 * 列表筛选与下架 / 恢复 / 删除全部委托 {@link PostModerationService}，不直连 post 模块的 internal 实现或表。
 */
@Tag(name = "admin-posts", description = "管理后台作品治理")
@SecurityRequirement(name = OpenApiConfig.BEARER_SCHEME_NAME)
@SaCheckPermission(AdminPermissions.POST_MANAGE)
@RestController
@RequestMapping("/api/v1/admin/posts")
class AdminPostController {

    private final PostModerationService postModerationService;

    AdminPostController(PostModerationService postModerationService) {
        this.postModerationService = postModerationService;
    }

    @Operation(summary = "分页查询管理后台作品列表")
    @GetMapping
    ApiResponse<PageResult<PostAdminSummary>> listPosts(
            @Parameter(description = "按作品状态过滤：PUBLISHED / TAKEDOWN / DELETED") @RequestParam(required = false)
                    String status,
            @Parameter(description = "按标题或正文关键词模糊搜索") @RequestParam(required = false) String keyword,
            @Parameter(description = "按作品形态过滤：TEXT / IMAGE / VIDEO") @RequestParam(required = false) String postType,
            @Parameter(description = "按作者用户 ID 过滤") @RequestParam(required = false) UUID authorId,
            @Parameter(description = "页码，从 1 起算") @RequestParam(required = false) Integer page,
            @Parameter(description = "每页条数") @RequestParam(required = false) Integer pageSize) {
        PostAdminQuery query = new PostAdminQuery(status, keyword, postType, authorId, page, pageSize);
        return ApiResponse.ok(postModerationService.search(query));
    }

    @Operation(summary = "下架违规作品（保留原可见性）")
    @PostMapping("/{postId}/takedown")
    ApiResponse<Void> takedownPost(@PathVariable UUID postId) {
        postModerationService.takedown(postId);
        return ApiResponse.ok();
    }

    @Operation(summary = "恢复被下架作品")
    @PostMapping("/{postId}/restore")
    ApiResponse<Void> restorePost(@PathVariable UUID postId) {
        postModerationService.restore(postId);
        return ApiResponse.ok();
    }

    @Operation(summary = "逻辑删除作品")
    @DeleteMapping("/{postId}")
    ApiResponse<Void> deletePost(@PathVariable UUID postId) {
        postModerationService.softDelete(postId);
        return ApiResponse.ok();
    }
}
