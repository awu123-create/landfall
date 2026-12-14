package com.landfall.module.ai.internal;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.landfall.common.id.UuidV7Generator;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

@TableName("audit_records")
class AuditRecordEntity {

    private static final int MAX_REASON_LENGTH = 500;

    @TableId
    UUID id;

    String targetType;
    UUID targetId;
    String decisionSource;
    String action;
    String fromAuditStatus;
    String toAuditStatus;
    String fromContentStatus;
    String toContentStatus;
    String reason;
    UUID operatorId;
    String modelName;
    Instant createdAt;

    static AuditRecordEntity create(
            String targetType,
            UUID targetId,
            String decisionSource,
            String action,
            String fromAuditStatus,
            String toAuditStatus,
            String fromContentStatus,
            String toContentStatus,
            String reason,
            UUID operatorId,
            String modelName) {
        AuditRecordEntity entity = new AuditRecordEntity();
        entity.id = UuidV7Generator.generate();
        entity.targetType = Objects.requireNonNull(targetType, "targetType must not be null");
        entity.targetId = Objects.requireNonNull(targetId, "targetId must not be null");
        entity.decisionSource = Objects.requireNonNull(decisionSource, "decisionSource must not be null");
        entity.action = Objects.requireNonNull(action, "action must not be null");
        entity.fromAuditStatus = fromAuditStatus;
        entity.toAuditStatus = Objects.requireNonNull(toAuditStatus, "toAuditStatus must not be null");
        entity.fromContentStatus = fromContentStatus;
        entity.toContentStatus = toContentStatus;
        entity.reason = truncateReason(reason);
        entity.operatorId = operatorId;
        entity.modelName = truncateModel(modelName);
        entity.createdAt = Instant.now();
        return entity;
    }

    UUID getId() {
        return id;
    }

    String getTargetType() {
        return targetType;
    }

    UUID getTargetId() {
        return targetId;
    }

    String getDecisionSource() {
        return decisionSource;
    }

    String getAction() {
        return action;
    }

    String getFromAuditStatus() {
        return fromAuditStatus;
    }

    String getToAuditStatus() {
        return toAuditStatus;
    }

    String getFromContentStatus() {
        return fromContentStatus;
    }

    String getToContentStatus() {
        return toContentStatus;
    }

    String getReason() {
        return reason;
    }

    UUID getOperatorId() {
        return operatorId;
    }

    String getModelName() {
        return modelName;
    }

    Instant getCreatedAt() {
        return createdAt;
    }

    private static String truncateReason(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String trimmed = raw.strip();
        return trimmed.length() <= MAX_REASON_LENGTH ? trimmed : trimmed.substring(0, MAX_REASON_LENGTH);
    }

    private static String truncateModel(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.strip();
        return trimmed.length() <= 64 ? trimmed : trimmed.substring(0, 64);
    }
}
