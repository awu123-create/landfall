package com.landfall.module.post.internal.query;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.UUID;

/** 详情聚合，对应契约里的 {@code PostDetailResp}。 */
@Schema(description = "作品详情")
public record PostDetailResp(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID postId,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String title,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String content,
        String coverUrl,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String contentType,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) PostAuthorResp author,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<PostTagResp> tags,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<PostMediaResp> media,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) PostStatsResp stats,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) PostRatingResp rating,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String createdAt,
        @Schema(description = "当前访问者互动状态；游客或依赖未接入时为 null") PostViewerStateResp currentUser) {}
