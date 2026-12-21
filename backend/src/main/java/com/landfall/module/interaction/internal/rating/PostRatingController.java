package com.landfall.module.interaction.internal.rating;

import com.landfall.common.api.ApiResponse;
import com.landfall.common.openapi.OpenApiConfig;
import com.landfall.module.auth.AuthContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "interaction", description = "作品互动（点赞、收藏、评分与评论）")
@RestController
@RequestMapping("/api/v1/posts")
class PostRatingController {

    private final PostRatingService postRatingService;
    private final AuthContext authContext;

    PostRatingController(PostRatingService postRatingService, AuthContext authContext) {
        this.postRatingService = postRatingService;
        this.authContext = authContext;
    }

    @Operation(summary = "给作品打分或改分（1~5 星，同一用户只保留一条记录，作者不可自评）")
    @SecurityRequirement(name = OpenApiConfig.BEARER_SCHEME_NAME)
    @PutMapping("/{postId}/rating")
    ApiResponse<PostRatingStateResp> rate(@PathVariable UUID postId, @Valid @RequestBody RatePostReq req) {
        return ApiResponse.ok(postRatingService.rate(authContext.requireUserId(), postId, req.score()));
    }
}
