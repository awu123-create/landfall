package com.landfall.module.post.internal.authoring;

import com.landfall.common.api.ApiResponse;
import com.landfall.common.openapi.OpenApiConfig;
import com.landfall.module.auth.AuthContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "post", description = "作品发布、编辑与关注流")
@RestController
@RequestMapping("/api/v1/posts")
class PostController {

    private final PostCommandService postCommandService;
    private final AuthContext authContext;

    PostController(PostCommandService postCommandService, AuthContext authContext) {
        this.postCommandService = postCommandService;
        this.authContext = authContext;
    }

    @Operation(summary = "发布作品（纯文本 / 1~9 图 / 单视频）", description = "作品形态由 assetIds 推导：为空为纯文本，全为图片为图文，单个视频为视频作品")
    @SecurityRequirement(name = OpenApiConfig.BEARER_SCHEME_NAME)
    @PostMapping
    ApiResponse<PostResp> createPost(@Valid @RequestBody CreatePostReq req) {
        return ApiResponse.ok(new PostResp(postCommandService.createPost(authContext.requireUserId(), req)));
    }

    @Operation(summary = "编辑作品", description = "仅作者可编辑；标签与素材集合整体替换，已删除作品按不存在返回 30001")
    @SecurityRequirement(name = OpenApiConfig.BEARER_SCHEME_NAME)
    @PutMapping("/{postId}")
    ApiResponse<Void> updatePost(@PathVariable UUID postId, @Valid @RequestBody UpdatePostReq req) {
        postCommandService.updatePost(authContext.requireUserId(), postId, req);
        return ApiResponse.ok();
    }

    @Operation(summary = "逻辑删除作品", description = "仅作者可删除；置终态 status=DELETED 并解绑关联媒体素材，保留可见性字段，重复删除幂等")
    @SecurityRequirement(name = OpenApiConfig.BEARER_SCHEME_NAME)
    @DeleteMapping("/{postId}")
    ApiResponse<Void> deletePost(@PathVariable UUID postId) {
        postCommandService.deletePost(authContext.requireUserId(), postId);
        return ApiResponse.ok();
    }

    @Operation(summary = "读取编辑草稿", description = "仅作者可读，回显标题、正文、可见性、标签与按展示顺序排列的素材 ID")
    @SecurityRequirement(name = OpenApiConfig.BEARER_SCHEME_NAME)
    @GetMapping("/{postId}/edit")
    ApiResponse<PostEditResp> getEditDraft(@PathVariable UUID postId) {
        return ApiResponse.ok(postCommandService.getEditDraft(authContext.requireUserId(), postId));
    }
}
