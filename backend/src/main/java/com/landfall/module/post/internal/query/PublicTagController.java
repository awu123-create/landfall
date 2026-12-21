package com.landfall.module.post.internal.query;

import com.landfall.common.api.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 公开热门标签读取入口（包 3）。
 *
 * <p>挂在 {@code /api/v1/public/**} 下，由安全配置的公开只读白名单放行，游客可直接访问。
 * 统计口径只算已发布且公开的作品，见 {@link PublicTagResp}。
 */
@Tag(name = "public-tag", description = "公开标签读取")
@RestController
@RequestMapping("/api/v1/public/tags")
class PublicTagController {

    /** 默认返回条数。 */
    private static final int DEFAULT_LIMIT = 30;

    /** 上限，超过时按上限返回而不是报错。 */
    private static final int MAX_LIMIT = 50;

    private final PostQueryService postQueryService;

    PublicTagController(PostQueryService postQueryService) {
        this.postQueryService = postQueryService;
    }

    @Operation(summary = "公开热门标签", description = "按关联的已发布公开作品数倒序；默认 30 条，最多 50 条")
    @GetMapping
    ApiResponse<List<PublicTagResp>> listHotTags(
            @Parameter(description = "返回条数，默认 30，取值收敛到 1~50") @RequestParam(required = false) Integer limit) {
        int resolved = limit == null ? DEFAULT_LIMIT : Math.clamp(limit, 1, MAX_LIMIT);
        return ApiResponse.ok(postQueryService.listHotTags(resolved));
    }
}
