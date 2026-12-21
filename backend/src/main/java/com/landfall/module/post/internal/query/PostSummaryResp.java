package com.landfall.module.post.internal.query;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.UUID;

/** 信息流与列表页使用的最小投影，对应契约里的 {@code PostSummaryResp}。 */
@Schema(description = "作品列表项")
public record PostSummaryResp(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID postId,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String title,
        String coverUrl,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String contentType,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) PostAuthorResp author,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<PostTagResp> tags,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) PostStatsResp stats,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String createdAt) {}
