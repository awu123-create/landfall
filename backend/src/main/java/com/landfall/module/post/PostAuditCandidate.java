package com.landfall.module.post;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * 异步 AI 合规复查候选作品快照。
 */
public record PostAuditCandidate(
        UUID postId,
        UUID authorId,
        String title,
        String content,
        List<String> tagNames,
        String status,
        String visibility,
        String auditStatus,
        Instant updatedAt) {}
