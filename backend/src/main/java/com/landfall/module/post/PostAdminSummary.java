package com.landfall.module.post;

import java.time.Instant;
import java.util.UUID;

/**
 * 管理后台作品列表行：仅暴露治理与展示所需字段，不下发正文。
 */
public record PostAdminSummary(
        UUID postId,
        String title,
        String postType,
        String status,
        String visibility,
        UUID authorId,
        String authorNickname,
        Instant createdAt) {}
