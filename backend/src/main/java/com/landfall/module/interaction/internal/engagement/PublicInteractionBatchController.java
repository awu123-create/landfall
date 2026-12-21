package com.landfall.module.interaction.internal.engagement;

import com.landfall.common.api.ApiResponse;
import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.module.auth.AuthContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 批量互动状态：列表页/卡片页一次查多作品，最多 50 个作品 id。 */
@Tag(name = "interaction", description = "作品互动（点赞、收藏、评分与评论）")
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

    @Operation(summary = "批量查询作品点赞/收藏状态与计数（逗号分隔的 postIds，最多 50 个；不可见作品不返回）")
    @GetMapping("/interaction-states")
    ApiResponse<List<BatchInteractionStateResp>> batchStates(@RequestParam String postIds) {
        if (postIds == null || postIds.isBlank()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "postIds 不能为空");
        }
        Set<UUID> ids = new LinkedHashSet<>();
        for (String raw : postIds.split(",")) {
            String text = raw.trim();
            if (text.isEmpty()) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "postIds 含空白项");
            }
            try {
                ids.add(UUID.fromString(text));
            } catch (IllegalArgumentException ex) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "postIds 含非法 UUID");
            }
        }
        if (ids.isEmpty() || ids.size() > MAX_POST_IDS) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "postIds 去重后必须在 1~" + MAX_POST_IDS + " 个之间");
        }
        return ApiResponse.ok(
                postInteractionService.batchStates(authContext.currentUserId().orElse(null), List.copyOf(ids)));
    }
}
