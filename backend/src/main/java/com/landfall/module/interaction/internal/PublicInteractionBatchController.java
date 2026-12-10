package com.landfall.module.interaction.internal;

import com.landfall.common.api.ApiResponse;
import com.landfall.module.auth.AuthContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 批量互动状态：列表页/卡片页一次查多作品，最多 50 个作品 id。 */
@Tag(name = "interaction", description = "批量互动状态")
@RestController
@RequestMapping("/api/v1/public/posts")
class PublicInteractionBatchController {

    private static final int MAX_POST_IDS = 50;

    private final PostInteractionService postInteractionService;
    private final AuthContext authContext;

    PublicInteractionBatchController(PostInteractionService postInteractionService, AuthContext authContext) {
        this.postInteractionService = postInteractionService;
        this.authContext = authContext;
    }

    @Operation(summary = "批量查询作品点赞/收藏状态与计数（逗号分隔的 postIds，最多 50 个）")
    @GetMapping("/interaction-states")
    ApiResponse<List<BatchInteractionStateResp>> batchStates(@RequestParam String postIds) {
        List<UUID> ids = Arrays.stream(postIds.split(","))
                .map(String::trim)
                .filter(text -> !text.isEmpty())
                .map(UUID::fromString)
                .distinct()
                .limit(MAX_POST_IDS)
                .toList();
        return ApiResponse.ok(
                postInteractionService.batchStates(authContext.currentUserId().orElse(null), ids));
    }
}
