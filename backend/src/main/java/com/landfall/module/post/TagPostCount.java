package com.landfall.module.post;

import java.util.Objects;
import java.util.UUID;

/**
 * 热门标签关联作品计数投影，供统计模块跨模块聚合标签分布。
 */
public record TagPostCount(UUID tagId, String tagName, long postCount) {

    public TagPostCount {
        Objects.requireNonNull(tagId, "tagId must not be null");
        Objects.requireNonNull(tagName, "tagName must not be null");
        if (postCount < 0) {
            throw new IllegalArgumentException("postCount must not be negative");
        }
    }
}
