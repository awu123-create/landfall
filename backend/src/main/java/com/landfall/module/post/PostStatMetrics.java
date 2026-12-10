package com.landfall.module.post;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.IntFunction;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * 供统计模块读取已发布作品总量、热门标签分布、内容形态占比与高分作品榜，避免跨模块直接访问 {@code posts}/{@code tags} 表或 post 内部实现。
 */
public class PostStatMetrics {

    private final LongSupplier publishedPostCounter;
    private final IntFunction<List<TagPostCount>> topTagsLookup;
    private final Supplier<Map<String, Long>> contentTypeDistributionLookup;
    private final IntFunction<List<TopRatedPostMetric>> topRatedPostsLookup;

    public PostStatMetrics(
            LongSupplier publishedPostCounter,
            IntFunction<List<TagPostCount>> topTagsLookup,
            Supplier<Map<String, Long>> contentTypeDistributionLookup,
            IntFunction<List<TopRatedPostMetric>> topRatedPostsLookup) {
        this.publishedPostCounter =
                Objects.requireNonNull(publishedPostCounter, "publishedPostCounter must not be null");
        this.topTagsLookup = Objects.requireNonNull(topTagsLookup, "topTagsLookup must not be null");
        this.contentTypeDistributionLookup =
                Objects.requireNonNull(contentTypeDistributionLookup, "contentTypeDistributionLookup must not be null");
        this.topRatedPostsLookup = Objects.requireNonNull(topRatedPostsLookup, "topRatedPostsLookup must not be null");
    }

    public long countPublishedPosts() {
        return publishedPostCounter.getAsLong();
    }

    public List<TagPostCount> topTags(int limit) {
        if (limit <= 0) {
            throw new IllegalArgumentException("limit must be positive");
        }
        return List.copyOf(topTagsLookup.apply(limit));
    }

    public Map<String, Long> countPublishedByContentType() {
        return Map.copyOf(contentTypeDistributionLookup.get());
    }

    public List<TopRatedPostMetric> topRatedPosts(int limit) {
        if (limit <= 0) {
            throw new IllegalArgumentException("limit must be positive");
        }
        return List.copyOf(topRatedPostsLookup.apply(limit));
    }
}
