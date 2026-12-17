package com.landfall.module.interaction;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;

/** 后台评论治理列表行：含被软删记录与举报统计，供包 6 评论管理页展示与复审。 */
public record CommentAdminSummary(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID commentId,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID postId,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID userId,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String nickname,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String content,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String status,
        UUID rootId,
        @Schema(description = "被举报次数；0 表示未被举报", requiredMode = Schema.RequiredMode.REQUIRED) int reportCount,
        @Schema(description = "最近一条举报原因；未被举报时为 null") String latestReportReason,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Instant createdAt) {}
