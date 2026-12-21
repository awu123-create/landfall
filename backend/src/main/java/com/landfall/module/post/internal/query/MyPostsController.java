package com.landfall.module.post.internal.query;

import com.landfall.common.api.ApiResponse;
import com.landfall.common.api.PageQuery;
import com.landfall.common.api.PageResult;
import com.landfall.common.api.PaginationProperties;
import com.landfall.module.auth.AuthContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 「我的作品」读取入口（包 3）。
 *
 * <p>与公开读取不同，本接口需要登录：返回当前用户自己的全部作品，包含私密、仅好友可见与已下架，
 * 但排除已逻辑删除的。仅供作者管理自己的内容，不对外暴露。
 */
@Tag(name = "my-post", description = "我的作品")
@RestController
@RequestMapping("/api/v1/posts/mine")
class MyPostsController {

    private final PostQueryService postQueryService;
    private final AuthContext authContext;
    private final PaginationProperties paginationProperties;

    MyPostsController(
            PostQueryService postQueryService, AuthContext authContext, PaginationProperties paginationProperties) {
        this.postQueryService = postQueryService;
        this.authContext = authContext;
        this.paginationProperties = paginationProperties;
    }

    @Operation(summary = "我的作品分页", description = "含私密与已下架，排除已删除；需登录")
    @SecurityRequirement(name = com.landfall.common.openapi.OpenApiConfig.BEARER_SCHEME_NAME)
    @GetMapping
    ApiResponse<PageResult<MyPostSummaryResp>> listMine(
            @Parameter(description = "页码，从 1 起算") @RequestParam(required = false) Integer page,
            @Parameter(description = "每页条数，超过上限时静默钳位") @RequestParam(required = false) Integer pageSize) {
        PageQuery query = paginationProperties.resolve(page, pageSize);
        return ApiResponse.ok(postQueryService.listMine(authContext.requireUserId(), query));
    }
}
