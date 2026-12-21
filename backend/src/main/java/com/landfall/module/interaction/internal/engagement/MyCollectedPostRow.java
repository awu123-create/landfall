package com.landfall.module.interaction.internal.engagement;

import com.landfall.module.post.CollectedPostSummary;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;

/**
 * 「我的收藏」列表行：定长分页保留本人收藏时间序；作品已删除、下架或转为不可见时 {@code available = false}，
 * 标题、正文与互动统计全部置空脱敏。
 */
record MyCollectedPostRow(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID postId,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean available,
        String title,
        String content,
        String postType,
        Instant createdAt,
        Integer likeCount,
        Integer collectCount,
        Integer commentCount,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Instant collectedAt) {

    static MyCollectedPostRow availableOf(CollectedPostSummary summary, Instant collectedAt) {
        return new MyCollectedPostRow(
                summary.postId(),
                true,
                summary.title(),
                summary.content(),
                summary.postType(),
                summary.createdAt(),
                summary.likeCount(),
                summary.collectCount(),
                summary.commentCount(),
                collectedAt);
    }

    static MyCollectedPostRow unavailableOf(UUID postId, Instant collectedAt) {
        return new MyCollectedPostRow(postId, false, null, null, null, null, null, null, null, collectedAt);
    }
}
