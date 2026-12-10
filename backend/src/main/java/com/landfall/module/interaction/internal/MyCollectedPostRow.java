package com.landfall.module.interaction.internal;

import java.time.Instant;
import java.util.UUID;

/** 「我的收藏」列表行：作品摘要 + 收藏时间。 */
record MyCollectedPostRow(
        UUID postId,
        String title,
        String content,
        String postType,
        Instant createdAt,
        Integer likeCount,
        Integer collectCount,
        Integer commentCount,
        Instant collectedAt) {}
