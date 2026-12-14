package com.landfall.module.interaction;

import java.util.UUID;

/**
 * 评论审核状态流转结果（用于同事务写入 {@code audit_records} 留痕）。
 */
public record CommentAuditTransition(
        UUID postId, String fromAuditStatus, String toAuditStatus, String fromStatus, String toStatus) {}
