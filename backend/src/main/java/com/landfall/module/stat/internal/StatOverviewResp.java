package com.landfall.module.stat.internal;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;

/**
 * 管理后台统计看板概览：总用户数、今日新增注册、今日 DAU、近 7 日每日趋势、已发布公开作品总数、热门标签分布、
 * 内容形态占比、高分作品榜与近 7 日活跃用户排行；DAU 与活跃榜排除已软删账号，所有作品统计仅含 PUBLISHED + PUBLIC。
 */
record StatOverviewResp(
        @Schema(description = "累计有效用户总数（不含已软删用户）", requiredMode = Schema.RequiredMode.REQUIRED) long totalUsers,
        @Schema(description = "今日新增注册用户数（Asia/Shanghai 自然日）", requiredMode = Schema.RequiredMode.REQUIRED)
                long todayNewUsers,
        @Schema(
                        description = "今日活跃用户数 DAU（Asia/Shanghai 自然日有行为且查询时未软删的去重用户数，排除已软删账号）",
                        requiredMode = Schema.RequiredMode.REQUIRED)
                long todayDau,
        @Schema(description = "统计基准日期（Asia/Shanghai，格式 YYYY-MM-DD）", requiredMode = Schema.RequiredMode.REQUIRED)
                LocalDate asOfDate,
        @Schema(
                        description = "近 7 日每日注册、活跃与新增有效公开作品趋势（按日期升序，缺失日补 0；DAU 排除已软删账号，作品仅含查询时 PUBLISHED + PUBLIC）",
                        requiredMode = Schema.RequiredMode.REQUIRED)
                List<DailyStatResp> dailyTrends,
        @Schema(
                        description = "累计已发布公开作品总数（仅 PUBLISHED + PUBLIC，排除 PRIVATE、FRIENDS、TAKEDOWN、DELETED）",
                        requiredMode = Schema.RequiredMode.REQUIRED)
                long totalPosts,
        @Schema(
                        description =
                                "热门标签 Top 10 分布（按关联已发布公开作品数倒序，仅 PUBLISHED + PUBLIC，排除 PRIVATE、FRIENDS、TAKEDOWN、DELETED）",
                        requiredMode = Schema.RequiredMode.REQUIRED)
                List<TagStatResp> topTags,
        @Schema(
                        description =
                                "内容类型占比分布（固定按 TEXT / IMAGE / VIDEO 补 0 返回，仅统计已发布公开作品，仅 PUBLISHED + PUBLIC，排除 PRIVATE、FRIENDS、TAKEDOWN、DELETED）",
                        requiredMode = Schema.RequiredMode.REQUIRED)
                List<ContentTypeStatResp> contentTypeDistribution,
        @Schema(
                        description =
                                "高分作品排行（按均分、评分数、点赞数倒序，仅含已发布公开且有评分的作品，仅 PUBLISHED + PUBLIC，排除 PRIVATE、FRIENDS、TAKEDOWN、DELETED）",
                        requiredMode = Schema.RequiredMode.REQUIRED)
                List<TopRatedPostStatResp> topRatedPosts,
        @Schema(
                        description = "近 7 日活跃用户 Top 8 排行（按活跃行为次数倒序、用户 ID 升序，排除已软删账号）",
                        requiredMode = Schema.RequiredMode.REQUIRED)
                List<ActiveUserStatResp> activeUsers) {

    StatOverviewResp {
        Objects.requireNonNull(asOfDate, "asOfDate must not be null");
        dailyTrends = List.copyOf(Objects.requireNonNull(dailyTrends, "dailyTrends must not be null"));
        topTags = List.copyOf(Objects.requireNonNull(topTags, "topTags must not be null"));
        contentTypeDistribution = List.copyOf(
                Objects.requireNonNull(contentTypeDistribution, "contentTypeDistribution must not be null"));
        topRatedPosts = List.copyOf(Objects.requireNonNull(topRatedPosts, "topRatedPosts must not be null"));
        activeUsers = List.copyOf(Objects.requireNonNull(activeUsers, "activeUsers must not be null"));
    }
}
