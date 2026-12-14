package com.landfall.module.interaction;

import java.util.UUID;

/**
 * 异步 AI 合规复查候选评论快照。
 */
public record CommentAuditCandidate(
        UUID commentId, UUID postId, UUID userId, String content, String status, String auditStatus) {}
