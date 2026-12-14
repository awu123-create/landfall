package com.landfall.module.interaction;

import java.time.Instant;
import java.util.UUID;

/**
 * 后台内容复审队列中的评论投影行（已排除 {@code PRIVATE}/{@code DELETED} 作品下的评论及 {@code DELETED} 评论）。
 */
public record CommentAuditQueueRow(
        UUID commentId,
        UUID postId,
        UUID authorId,
        String content,
        String status,
        String auditStatus,
        Instant createdAt) {}
