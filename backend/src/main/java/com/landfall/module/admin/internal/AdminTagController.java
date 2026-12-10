package com.landfall.module.admin.internal;

import cn.dev33.satoken.annotation.SaCheckPermission;
import com.landfall.common.api.ApiResponse;
import com.landfall.common.api.PageResult;
import com.landfall.common.openapi.OpenApiConfig;
import com.landfall.module.post.TagAdminQuery;
import com.landfall.module.post.TagModerationService;
import com.landfall.module.post.TagSummary;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理后台标签治理入口：分页筛选、改名与删除委托 {@link TagModerationService}，
 * 标签名归一化与重名冲突（{@code 30204}）由门面统一裁决。
 */
@Tag(name = "admin-tags", description = "管理后台标签治理")
@SecurityRequirement(name = OpenApiConfig.BEARER_SCHEME_NAME)
@SaCheckPermission(AdminPermissions.TAG_MANAGE)
@RestController
@RequestMapping("/api/v1/admin/tags")
class AdminTagController {

    private final TagModerationService tagModerationService;

    AdminTagController(TagModerationService tagModerationService) {
        this.tagModerationService = tagModerationService;
    }

    @Operation(summary = "分页查询管理后台标签列表")
    @GetMapping
    ApiResponse<PageResult<TagSummary>> listTags(
            @Parameter(description = "按标签名模糊搜索") @RequestParam(required = false) String keyword,
            @Parameter(description = "页码，从 1 起算") @RequestParam(required = false) Integer page,
            @Parameter(description = "每页条数") @RequestParam(required = false) Integer pageSize) {
        return ApiResponse.ok(tagModerationService.search(new TagAdminQuery(keyword, page, pageSize)));
    }

    @Operation(summary = "重命名标签")
    @PutMapping("/{tagId}")
    ApiResponse<Void> renameTag(@PathVariable UUID tagId, @Valid @RequestBody UpdateAdminTagReq req) {
        tagModerationService.rename(tagId, req.name());
        return ApiResponse.ok();
    }

    @Operation(summary = "删除标签（解除与作品的关联）")
    @DeleteMapping("/{tagId}")
    ApiResponse<Void> deleteTag(@PathVariable UUID tagId) {
        tagModerationService.delete(tagId);
        return ApiResponse.ok();
    }
}
