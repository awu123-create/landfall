package com.landfall.module.post.internal;

import com.landfall.common.api.ApiResponse;
import com.landfall.common.api.PageQuery;
import com.landfall.common.api.PageResult;
import com.landfall.common.api.PaginationProperties;
import com.landfall.module.auth.AuthContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 作品公开读取入口（包 3）。
 *
 * <p>路径挂在 {@code /api/v1/public/**} 下，由安全配置逐条显式放行；携带有效令牌时注入访问者上下文，
 * 用于作者本人可见自己的私密作品。写入链路归包 2 的 {@link PostController}，本类只读。
 */
@Tag(name = "public-post", description = "作品公开读取")
@RestController
@RequestMapping("/api/v1/public/posts")
class PublicPostController {

    private final PostQueryService postQueryService;
    private final AuthContext authContext;
    private final PaginationProperties paginationProperties;

    PublicPostController(
            PostQueryService postQueryService, AuthContext authContext, PaginationProperties paginationProperties) {
        this.postQueryService = postQueryService;
        this.authContext = authContext;
        this.paginationProperties = paginationProperties;
    }

    @Operation(summary = "发现流分页", description = "公开可见的作品分页；游客也可访问")
    @GetMapping
    ApiResponse<PageResult<PostSummaryResp>> listFeed(
            @Parameter(description = "页码，从 1 起算") @RequestParam(required = false) Integer page,
            @Parameter(description = "每页条数，超过上限时静默钳位") @RequestParam(required = false) Integer pageSize,
            @Parameter(description = "排序档位：LATEST / HOT / TOP_RATED / RECOMMEND") @RequestParam(required = false)
                    String sort,
            @Parameter(description = "只看该作者的作品（个人主页作品区）") @RequestParam(required = false) UUID authorId) {
        PageQuery query = paginationProperties.resolve(page, pageSize);
        return ApiResponse.ok(postQueryService.listFeed(
                authContext.currentUserId().orElse(null), authorId, query, PostSort.parse(sort)));
    }

    @Operation(summary = "多维检索", description = "关键词 / 多标签 AND / 发布日期区间 / 内容形态；至少一个筛选条件")
    @GetMapping("/search")
    ApiResponse<PageResult<PostSummaryResp>> search(
            @Parameter(description = "关键词，匹配标题与正文（ILIKE）") @RequestParam(required = false) String keyword,
            @Parameter(description = "标签 ID，可重复传；语义为 AND") @RequestParam(required = false) List<UUID> tagIds,
            @Parameter(description = "发布日起点，含当日")
                    @RequestParam(required = false)
                    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
                    LocalDate from,
            @Parameter(description = "发布日终点，含当日")
                    @RequestParam(required = false)
                    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
                    LocalDate to,
            @Parameter(description = "内容形态：TEXT / IMAGE / VIDEO") @RequestParam(required = false) String contentType,
            @Parameter(description = "页码，从 1 起算") @RequestParam(required = false) Integer page,
            @Parameter(description = "每页条数，超过上限时静默钳位") @RequestParam(required = false) Integer pageSize,
            @Parameter(description = "排序档位：LATEST / HOT / TOP_RATED / RECOMMEND") @RequestParam(required = false)
                    String sort) {
        PageQuery query = paginationProperties.resolve(page, pageSize);
        PostSearchCriteria criteria = new PostSearchCriteria(keyword, tagIds, from, to, contentType);
        return ApiResponse.ok(postQueryService.search(
                authContext.currentUserId().orElse(null), criteria, query, PostSort.parse(sort)));
    }

    @Operation(summary = "作品详情", description = "不存在与无权查看统一返回 404 / 30001")
    @GetMapping("/{postId:[0-9a-fA-F\\-]{36}}")
    ApiResponse<PostDetailResp> getDetail(@PathVariable UUID postId) {
        return ApiResponse.ok(
                postQueryService.getDetail(authContext.currentUserId().orElse(null), postId));
    }
}
