package com.landfall.module.moderation.internal;

import cn.dev33.satoken.annotation.SaCheckPermission;
import com.landfall.common.api.ApiResponse;
import com.landfall.common.api.PageResult;
import com.landfall.common.openapi.OpenApiConfig;
import com.landfall.module.moderation.SensitiveWordLevel;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "moderation", description = "敏感词库与内容审核")
@RestController
@RequestMapping("/api/v1/admin/sensitive-words")
class SensitiveWordController {

    private final SensitiveWordService sensitiveWordService;

    SensitiveWordController(SensitiveWordService sensitiveWordService) {
        this.sensitiveWordService = sensitiveWordService;
    }

    @Operation(summary = "分页查询敏感词库")
    @SecurityRequirement(name = OpenApiConfig.BEARER_SCHEME_NAME)
    @SaCheckPermission("admin:word:manage")
    @GetMapping
    ApiResponse<PageResult<SensitiveWordResp>> listSensitiveWords(
            @Parameter(description = "按词条或分类模糊搜索") @RequestParam(required = false) String keyword,
            @Parameter(description = "按敏感级别过滤：HIGH / NORMAL") @RequestParam(required = false) SensitiveWordLevel level,
            @Parameter(description = "按启用状态过滤") @RequestParam(required = false) Boolean enabled,
            @Parameter(description = "页码，从 1 起算") @RequestParam(required = false) Integer page,
            @Parameter(description = "每页条数") @RequestParam(required = false) Integer pageSize) {
        return ApiResponse.ok(sensitiveWordService.list(keyword, level, enabled, page, pageSize));
    }

    @Operation(summary = "新增敏感词并热更新 DFA 词库")
    @SecurityRequirement(name = OpenApiConfig.BEARER_SCHEME_NAME)
    @SaCheckPermission("admin:word:manage")
    @PostMapping
    ApiResponse<SensitiveWordResp> createSensitiveWord(@Valid @RequestBody CreateSensitiveWordReq req) {
        return ApiResponse.ok(sensitiveWordService.create(req));
    }

    @Operation(summary = "更新敏感词并热更新 DFA 词库")
    @SecurityRequirement(name = OpenApiConfig.BEARER_SCHEME_NAME)
    @SaCheckPermission("admin:word:manage")
    @PutMapping("/{wordId}")
    ApiResponse<SensitiveWordResp> updateSensitiveWord(
            @PathVariable UUID wordId, @Valid @RequestBody UpdateSensitiveWordReq req) {
        return ApiResponse.ok(sensitiveWordService.update(wordId, req));
    }

    @Operation(summary = "删除敏感词并热更新 DFA 词库")
    @SecurityRequirement(name = OpenApiConfig.BEARER_SCHEME_NAME)
    @SaCheckPermission("admin:word:manage")
    @DeleteMapping("/{wordId}")
    ApiResponse<Void> deleteSensitiveWord(@PathVariable UUID wordId) {
        sensitiveWordService.delete(wordId);
        return ApiResponse.ok();
    }

    @Operation(summary = "在线测试文本是否命中当前 DFA 敏感词库")
    @SecurityRequirement(name = OpenApiConfig.BEARER_SCHEME_NAME)
    @SaCheckPermission("admin:word:manage")
    @PostMapping("/check")
    ApiResponse<SensitiveWordCheckResp> checkSensitiveText(@Valid @RequestBody SensitiveWordCheckReq req) {
        return ApiResponse.ok(sensitiveWordService.checkText(req));
    }
}
