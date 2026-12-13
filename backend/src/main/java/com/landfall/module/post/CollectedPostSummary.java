package com.landfall.module.post;

import java.time.Instant;
import java.util.UUID;

/** 「我的收藏」中对当前访问者仍可见的作品摘要。 */
public record CollectedPostSummary(
        UUID postId,
        String title,
        String content,
        String postType,
        Instant createdAt,
        int likeCount,
        int collectCount,
        int commentCount) {}
