package com.landfall.module.post;

import java.time.Instant;
import java.util.UUID;

/**
 * 后台内容复审队列中的作品投影行（已排除 {@code PRIVATE} 与 {@code DELETED}）。
 */
public record PostAuditQueueRow(
        UUID postId,
        UUID authorId,
        String title,
        String content,
        String postType,
        String status,
        String visibility,
        String auditStatus,
        Instant createdAt) {}
