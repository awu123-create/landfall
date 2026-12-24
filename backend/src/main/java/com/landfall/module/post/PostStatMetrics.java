package com.landfall.module.post;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.IntFunction;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * 供统计模块读取已发布作品总量、按自然日新增的有效公开作品数、热门标签分布、内容形态占比与高分作品榜，
 * 避免跨模块直接访问 {@code posts}/{@code tags} 表或 post 内部实现。
 */
public class PostStatMetrics {

    /** 按自然日统计有效公开作品创建数的查询端口，由 {@code module.post} 内部实现注入。 */
    @FunctionalInterface
    public interface DailyPublishedPostLookup {
        Map<LocalDate, Long> countDaily(Instant fromInclusive, Instant toExclusive, ZoneId zone);
    }

    private final LongSupplier publishedPostCounter;
    private final IntFunction<List<TagPostCount>> topTagsLookup;
    private final Supplier<Map<String, Long>> contentTypeDistributionLookup;
    private final IntFunction<List<TopRatedPostMetric>> topRatedPostsLookup;
    private final DailyPublishedPostLookup dailyPublishedPostLookup;

    public PostStatMetrics(
            LongSupplier publishedPostCounter,
            IntFunction<List<TagPostCount>> topTagsLookup,
            Supplier<Map<String, Long>> contentTypeDistributionLookup,
            IntFunction<List<TopRatedPostMetric>> topRatedPostsLookup,
            DailyPublishedPostLookup dailyPublishedPostLookup) {
        this.publishedPostCounter =
                Objects.requireNonNull(publishedPostCounter, "publishedPostCounter must not be null");
        this.topTagsLookup = Objects.requireNonNull(topTagsLookup, "topTagsLookup must not be null");
        this.contentTypeDistributionLookup =
                Objects.requireNonNull(contentTypeDistributionLookup, "contentTypeDistributionLookup must not be null");
        this.topRatedPostsLookup = Objects.requireNonNull(topRatedPostsLookup, "topRatedPostsLookup must not be null");
        this.dailyPublishedPostLookup =
                Objects.requireNonNull(dailyPublishedPostLookup, "dailyPublishedPostLookup must not be null");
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

    /**
     * 按自然日统计窗口内创建、且查询时仍为 {@code PUBLISHED + PUBLIC} 的作品数；缺失日期不出现，由调用方补 0。
     *
     * @param fromInclusive 左闭起点
     * @param toExclusive 右开终点
     * @param zone 归日时区
     */
    public Map<LocalDate, Long> countDailyPublishedPosts(Instant fromInclusive, Instant toExclusive, ZoneId zone) {
        Objects.requireNonNull(fromInclusive, "fromInclusive must not be null");
        Objects.requireNonNull(toExclusive, "toExclusive must not be null");
        Objects.requireNonNull(zone, "zone must not be null");
        if (!fromInclusive.isBefore(toExclusive)) {
            throw new IllegalArgumentException("fromInclusive must be before toExclusive");
        }
        return Map.copyOf(dailyPublishedPostLookup.countDaily(fromInclusive, toExclusive, zone));
    }
}
