package com.landfall.module.post;

/**
 * 作品审核状态流转结果（用于同事务写入 {@code audit_records} 留痕）。
 */
public record PostAuditTransition(String fromAuditStatus, String toAuditStatus, String fromStatus, String toStatus) {}
