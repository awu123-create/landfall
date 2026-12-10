package com.landfall.module.interaction;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;

/** 后台评论治理列表行：含被软删记录，供包 6 评论管理页展示与复审。 */
public record CommentAdminSummary(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID commentId,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID postId,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID userId,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String nickname,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String content,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String status,
        UUID rootId,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Instant createdAt) {}
