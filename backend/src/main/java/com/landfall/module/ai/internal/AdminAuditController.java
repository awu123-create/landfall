package com.landfall.module.ai.internal;

import cn.dev33.satoken.annotation.SaCheckPermission;
import com.landfall.common.api.ApiResponse;
import com.landfall.common.api.PageResult;
import com.landfall.common.openapi.OpenApiConfig;
import com.landfall.module.ai.AuditTargetType;
import com.landfall.module.auth.AuthContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "admin-audit", description = "管理后台内容复审与留痕")
@SecurityRequirement(name = OpenApiConfig.BEARER_SCHEME_NAME)
@SaCheckPermission("admin:audit:review")
@RestController
@RequestMapping("/api/v1/admin/audit")
class AdminAuditController {

    private final AuditReviewService auditReviewService;
    private final AuthContext authContext;

    AdminAuditController(AuditReviewService auditReviewService, AuthContext authContext) {
        this.auditReviewService = auditReviewService;
        this.authContext = authContext;
    }

    @Operation(summary = "分页查询内容复审队列（默认待人工复审，彻底隔离私密作品）")
    @GetMapping("/queue")
    ApiResponse<PageResult<AuditQueueItemResp>> listAuditQueue(
            @Parameter(description = "对象类型：POST / COMMENT") @RequestParam(required = false) AuditTargetType targetType,
            @Parameter(description = "审核状态：默认 MANUAL_REVIEW，传 ALL 查全部状态") @RequestParam(required = false)
                    String auditStatus,
            @Parameter(description = "按标题或正文关键词模糊搜索") @RequestParam(required = false) String keyword,
            @Parameter(description = "页码，从 1 起算") @RequestParam(required = false) Integer page,
            @Parameter(description = "每页条数") @RequestParam(required = false) Integer pageSize) {
        return ApiResponse.ok(auditReviewService.listQueue(targetType, auditStatus, keyword, page, pageSize));
    }

    @Operation(summary = "人工复审通过（恢复公开展示并保留原可见性）")
    @PostMapping("/{targetType}/{targetId}/approve")
    ApiResponse<Void> approveAuditItem(
            @PathVariable AuditTargetType targetType,
            @PathVariable UUID targetId,
            @Valid @RequestBody(required = false) AuditDecisionReq req) {
        String reason = req == null ? null : req.reason();
        auditReviewService.review(authContext.requireUserId(), targetType, targetId, true, reason);
        return ApiResponse.ok();
    }

    @Operation(summary = "人工复审驳回并下架（保留原可见性，同步修正评论计数）")
    @PostMapping("/{targetType}/{targetId}/reject")
    ApiResponse<Void> rejectAuditItem(
            @PathVariable AuditTargetType targetType,
            @PathVariable UUID targetId,
            @Valid @RequestBody(required = false) AuditDecisionReq req) {
        String reason = req == null ? null : req.reason();
        auditReviewService.review(authContext.requireUserId(), targetType, targetId, false, reason);
        return ApiResponse.ok();
    }

    @Operation(summary = "分页查询审核留痕记录（隔离私密作品）")
    @GetMapping("/records")
    ApiResponse<PageResult<AuditRecordResp>> listAuditRecords(
            @Parameter(description = "对象类型：POST / COMMENT") @RequestParam(required = false) AuditTargetType targetType,
            @Parameter(description = "对象 ID") @RequestParam(required = false) UUID targetId,
            @Parameter(description = "裁决来源：DFA / AI / MANUAL / SYSTEM") @RequestParam(required = false)
                    String decisionSource,
            @Parameter(description = "页码，从 1 起算") @RequestParam(required = false) Integer page,
            @Parameter(description = "每页条数") @RequestParam(required = false) Integer pageSize) {
        return ApiResponse.ok(auditReviewService.listRecords(targetType, targetId, decisionSource, page, pageSize));
    }
}
