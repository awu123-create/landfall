package com.landfall.module.interaction.internal.rating;

import com.landfall.common.api.ApiResponse;
import com.landfall.module.auth.AuthContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 公开评分状态读取：游客可读，登录时叠加自己的 myScore。 */
@Tag(name = "interaction", description = "作品互动（点赞、收藏、评分与评论）")
@RestController
@RequestMapping("/api/v1/public/posts")
class PublicPostRatingController {

    private final PostRatingService postRatingService;
    private final AuthContext authContext;

    PublicPostRatingController(PostRatingService postRatingService, AuthContext authContext) {
        this.postRatingService = postRatingService;
        this.authContext = authContext;
    }

    @Operation(summary = "查询作品评分（均分、人数与我的评分）")
    @GetMapping("/{postId}/rating")
    ApiResponse<PostRatingStateResp> ratingState(@PathVariable UUID postId) {
        return ApiResponse.ok(
                postRatingService.state(authContext.currentUserId().orElse(null), postId));
    }
}
