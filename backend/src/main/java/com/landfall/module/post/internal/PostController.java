package com.landfall.module.post.internal;

import com.landfall.common.api.ApiResponse;
import com.landfall.common.api.PageQuery;
import com.landfall.common.api.PageResult;
import com.landfall.common.api.PaginationProperties;
import com.landfall.common.openapi.OpenApiConfig;
import com.landfall.module.auth.AuthContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "post", description = "作品发布与关注流")
@RestController
@RequestMapping("/api/v1/posts")
class PostController {

    private final PostCommandService postCommandService;
    private final PostQueryService postQueryService;
    private final AuthContext authContext;
    private final PaginationProperties paginationProperties;

    PostController(
            PostCommandService postCommandService,
            PostQueryService postQueryService,
            AuthContext authContext,
            PaginationProperties paginationProperties) {
        this.postCommandService = postCommandService;
        this.postQueryService = postQueryService;
        this.authContext = authContext;
        this.paginationProperties = paginationProperties;
    }

    @Operation(summary = "发布作品（纯文本 / 1~9 图 / 单视频）", description = "作品形态由 assetIds 推导：为空为纯文本，全为图片为图文，单个视频为视频作品")
    @SecurityRequirement(name = OpenApiConfig.BEARER_SCHEME_NAME)
    @PostMapping
    ApiResponse<PostResp> createPost(@Valid @RequestBody CreatePostReq req) {
        return ApiResponse.ok(new PostResp(postCommandService.createPost(authContext.requireUserId(), req)));
    }

    @Operation(summary = "关注流分页", description = "只返回当前用户已关注作者的作品；互关作者的仅好友可见作品同样可见")
    @SecurityRequirement(name = OpenApiConfig.BEARER_SCHEME_NAME)
    @GetMapping("/following")
    ApiResponse<PageResult<PostSummaryResp>> listFollowingFeed(
            @Parameter(description = "页码，从 1 起算") @RequestParam(required = false) Integer page,
            @Parameter(description = "每页条数，超过上限时静默钳位") @RequestParam(required = false) Integer pageSize,
            @Parameter(description = "排序档位：LATEST / HOT / TOP_RATED / RECOMMEND") @RequestParam(required = false)
                    String sort) {
        PageQuery query = paginationProperties.resolve(page, pageSize);
        return ApiResponse.ok(
                postQueryService.listFollowingFeed(authContext.requireUserId(), query, PostSort.parse(sort)));
    }
}
