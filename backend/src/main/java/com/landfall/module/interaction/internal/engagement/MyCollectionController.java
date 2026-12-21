package com.landfall.module.interaction.internal.engagement;

import com.landfall.common.api.ApiResponse;
import com.landfall.common.api.PageResult;
import com.landfall.common.openapi.OpenApiConfig;
import com.landfall.module.auth.AuthContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "interaction", description = "作品互动（点赞、收藏、评分与评论）")
@RestController
@RequestMapping("/api/v1/me")
class MyCollectionController {

    private final MyCollectionService myCollectionService;
    private final AuthContext authContext;

    MyCollectionController(MyCollectionService myCollectionService, AuthContext authContext) {
        this.myCollectionService = myCollectionService;
        this.authContext = authContext;
    }

    @Operation(summary = "我的收藏作品分页（仅本人，按收藏时间倒序）")
    @SecurityRequirement(name = OpenApiConfig.BEARER_SCHEME_NAME)
    @GetMapping("/collections")
    ApiResponse<PageResult<MyCollectedPostRow>> myCollections(
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer pageSize) {
        return ApiResponse.ok(myCollectionService.page(authContext.requireUserId(), page, pageSize));
    }
}
