package com.landfall.module.ai.internal;

import com.landfall.module.ai.AuditTargetType;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;

@Schema(description = "后台内容复审队列条目")
record AuditQueueItemResp(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) AuditTargetType targetType,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID targetId,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID postId,
        String title,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String content,
        String postType,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID authorId,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String authorNickname,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String contentStatus,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String auditStatus,
        String visibility,
        String latestSource,
        String latestReason,
        Instant latestAuditAt,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Instant createdAt) {}
