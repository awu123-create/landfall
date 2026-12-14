package com.landfall.module.stat.internal;

import cn.dev33.satoken.annotation.SaCheckPermission;
import com.landfall.common.api.ApiResponse;
import com.landfall.common.openapi.OpenApiConfig;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "stat", description = "管理后台活跃统计")
@RestController
@RequestMapping("/api/v1/admin/stats")
class StatController {

    private final StatQueryService statQueryService;

    StatController(StatQueryService statQueryService) {
        this.statQueryService = statQueryService;
    }

    @Operation(summary = "查询管理后台统计看板概览（核心指标、近 7 日注册/活跃/发帖趋势、热门标签、内容类型占比、高分作品榜与活跃用户排行）")
    @SecurityRequirement(name = OpenApiConfig.BEARER_SCHEME_NAME)
    @SaCheckPermission("admin:stat:view")
    @GetMapping("/overview")
    ApiResponse<StatOverviewResp> statOverview() {
        return ApiResponse.ok(statQueryService.overview());
    }
}
