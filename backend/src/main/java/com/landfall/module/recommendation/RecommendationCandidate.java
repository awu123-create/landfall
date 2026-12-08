package com.landfall.module.recommendation;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * 推荐排序候选作品特征：互动计数、评分、发布时间与归一化标签 ID 集合。
 */
public record RecommendationCandidate(
        UUID postId,
        int likeCount,
        int collectCount,
        int commentCount,
        int ratingCount,
        BigDecimal ratingAvg,
        Instant createdAt,
        Set<UUID> tagIds) {

    public RecommendationCandidate {
        Objects.requireNonNull(postId, "postId must not be null");
        Objects.requireNonNull(ratingAvg, "ratingAvg must not be null");
        Objects.requireNonNull(createdAt, "createdAt must not be null");
        tagIds = Set.copyOf(Objects.requireNonNull(tagIds, "tagIds must not be null"));
    }
}
