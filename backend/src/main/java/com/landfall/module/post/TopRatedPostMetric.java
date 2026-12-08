package com.landfall.module.post;

import java.math.BigDecimal;
import java.util.Objects;
import java.util.UUID;

/**
 * 高分作品排行指标投影，供统计模块聚合高分作品榜单。
 */
public record TopRatedPostMetric(
        UUID postId,
        String title,
        String authorNickname,
        String contentType,
        BigDecimal ratingAvg,
        int ratingCount,
        int likeCount) {

    public TopRatedPostMetric {
        Objects.requireNonNull(postId, "postId must not be null");
        Objects.requireNonNull(title, "title must not be null");
        Objects.requireNonNull(authorNickname, "authorNickname must not be null");
        Objects.requireNonNull(contentType, "contentType must not be null");
        Objects.requireNonNull(ratingAvg, "ratingAvg must not be null");
        if (ratingCount < 0) {
            throw new IllegalArgumentException("ratingCount must not be negative");
        }
        if (likeCount < 0) {
            throw new IllegalArgumentException("likeCount must not be negative");
        }
    }
}
