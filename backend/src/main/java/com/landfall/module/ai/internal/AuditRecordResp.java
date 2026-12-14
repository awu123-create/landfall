package com.landfall.module.ai.internal;

import com.landfall.module.ai.AuditTargetType;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;

@Schema(description = "内容审核留痕记录")
record AuditRecordResp(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID recordId,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) AuditTargetType targetType,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID targetId,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String decisionSource,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String action,
        String fromAuditStatus,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String toAuditStatus,
        String fromContentStatus,
        String toContentStatus,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String reason,
        UUID operatorId,
        String operatorNickname,
        String modelName,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Instant createdAt) {}
