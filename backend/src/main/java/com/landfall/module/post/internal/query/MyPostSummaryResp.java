package com.landfall.module.post.internal.query;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.UUID;

/** 「我的作品」条目：在公开摘要之上补出可见范围与治理状态，供作者管理自己的内容。 */
@Schema(description = "我的作品条目")
public record MyPostSummaryResp(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID postId,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String title,
        String coverUrl,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String contentType,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) PostAuthorResp author,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<PostTagResp> tags,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) PostStatsResp stats,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String createdAt,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "PUBLIC / FRIENDS / PRIVATE")
                String visibility,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "PUBLISHED / TAKEDOWN") String status) {}
