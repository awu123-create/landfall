package com.landfall.module.ai.internal;

import com.landfall.common.api.ApiResponse;
import com.landfall.common.openapi.OpenApiConfig;
import com.landfall.module.auth.AuthContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "ai", description = "大模型创作助手与内容总结")
@SecurityRequirement(name = OpenApiConfig.BEARER_SCHEME_NAME)
@RestController
@RequestMapping("/api/v1/ai")
class AiController {

    private final AiAssistService aiAssistService;
    private final AuthContext authContext;

    AiController(AiAssistService aiAssistService, AuthContext authContext) {
        this.aiAssistService = aiAssistService;
        this.authContext = authContext;
    }

    @Operation(summary = "查询当前登录用户今日 AI 配额")
    @GetMapping("/quota")
    ApiResponse<AiQuotaResp> getAiQuota() {
        return ApiResponse.ok(aiAssistService.getQuota(authContext.requireUserId()));
    }

    @Operation(summary = "发布页 AI 创作助手（推荐标签、润色正文、生成摘要）")
    @PostMapping("/publish-assist")
    ApiResponse<AiPublishAssistResp> publishAssist(@Valid @RequestBody AiPublishAssistReq req) {
        return ApiResponse.ok(aiAssistService.publishAssist(authContext.requireUserId(), req));
    }

    @Operation(summary = "作品详情页 AI 正文与公开评论双总结（先验可见性，无权返回 404/30001）")
    @PostMapping("/posts/{postId}/summary")
    ApiResponse<AiPostSummaryResp> summarizePost(@PathVariable UUID postId) {
        return ApiResponse.ok(aiAssistService.summarizePost(authContext.requireUserId(), postId));
    }
}
