package com.landfall.module.interaction.internal.engagement;

import com.landfall.common.api.ApiResponse;
import com.landfall.module.auth.AuthContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 公开互动状态读取：游客可读（liked / collected 恒为 false），登录时叠加当前访问者状态。
 */
@Tag(name = "interaction", description = "作品互动（点赞、收藏、评分与评论）")
@RestController
@RequestMapping("/api/v1/public/posts")
class PublicPostInteractionController {

    private final PostInteractionService postInteractionService;
    private final AuthContext authContext;

    PublicPostInteractionController(PostInteractionService postInteractionService, AuthContext authContext) {
        this.postInteractionService = postInteractionService;
        this.authContext = authContext;
    }

    @Operation(summary = "查询作品互动状态（游客可读，登录时叠加当前访问者点赞/收藏态）")
    @GetMapping("/{postId}/interaction")
    ApiResponse<PostInteractionStateResp> interactionState(@PathVariable UUID postId) {
        return ApiResponse.ok(
                postInteractionService.state(authContext.currentUserId().orElse(null), postId));
    }
}
