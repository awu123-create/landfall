package com.landfall.module.recommendation;

import com.landfall.common.activity.ActivityAction;
import com.landfall.common.activity.ActivityLogQuery;
import com.landfall.common.activity.UserPostActivity;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * 基础推荐排序服务：融合互动热度、时间衰减（重力曲线）与用户近期标签偏好。
 *
 * <p>游客或无近期互动行为的冷启动用户，标签偏好权重为空，标签加权系数平滑退化为 {@code 1.0}（纯互动热度 + 时间衰减）。
 */
@Service
public class PostRecommendationRanker {

    static final Duration ACTIVITY_LOOKBACK = Duration.ofDays(30);
    static final int RECENT_ACTIVITY_LIMIT = 100;

    private static final double GRAVITY_OFFSET_HOURS = 2.0;
    private static final double TIME_DECAY_EXPONENT = 1.2;
    private static final double TAG_BOOST_COEFFICIENT = 1.5;
    private static final double ACTIVITY_HALF_DECAY_DAYS = 7.0;

    private final ActivityLogQuery activityLogQuery;
    private final Clock clock;

    @Autowired
    public PostRecommendationRanker(ActivityLogQuery activityLogQuery) {
        this(activityLogQuery, Clock.systemUTC());
    }

    PostRecommendationRanker(ActivityLogQuery activityLogQuery, Clock clock) {
        this.activityLogQuery = Objects.requireNonNull(activityLogQuery, "activityLogQuery must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    /**
     * 读取访问者近 30 天内有作品目标的互动流水并按行为类型与新鲜度计算每篇已互动作品的偏好权重。
     * 游客或冷启动用户直接返回空 Map。
     */
    public Map<UUID, Double> loadUserInteractedPostWeights(UUID viewerId) {
        if (viewerId == null) {
            return Map.of();
        }
        Instant now = Instant.now(clock);
        Instant sinceInclusive = now.minus(ACTIVITY_LOOKBACK);
        List<UserPostActivity> activities =
                activityLogQuery.findRecentPostActivities(viewerId, sinceInclusive, RECENT_ACTIVITY_LIMIT);
        if (activities.isEmpty()) {
            return Map.of();
        }

        Map<UUID, Double> weights = new HashMap<>();
        for (UserPostActivity activity : activities) {
            double baseWeight = actionWeight(activity.actionType());
            if (baseWeight <= 0.0) {
                continue;
            }
            double ageDays =
                    Math.max(0.0, Duration.between(activity.createdAt(), now).toSeconds() / 86_400.0);
            double decayedWeight = baseWeight / (1.0 + ageDays / ACTIVITY_HALF_DECAY_DAYS);
            weights.merge(activity.postId(), decayedWeight, Double::sum);
        }
        return Map.copyOf(weights);
    }

    /**
     * 对候选作品按「互动热度 × 时间衰减 × 标签偏好加权」倒序重排，同分按发布时间与作品 ID 倒序稳定打破平局。
     */
    public List<UUID> rank(List<RecommendationCandidate> candidates, Map<UUID, Double> preferredTagWeights) {
        Objects.requireNonNull(candidates, "candidates must not be null");
        Objects.requireNonNull(preferredTagWeights, "preferredTagWeights must not be null");
        if (candidates.isEmpty()) {
            return List.of();
        }

        Instant now = Instant.now(clock);
        List<ScoredCandidate> scored = new ArrayList<>(candidates.size());
        for (RecommendationCandidate candidate : candidates) {
            double score = computeScore(candidate, preferredTagWeights, now);
            scored.add(new ScoredCandidate(candidate.postId(), candidate.createdAt(), score));
        }
        scored.sort(Comparator.comparingDouble(ScoredCandidate::score)
                .reversed()
                .thenComparing(ScoredCandidate::createdAt, Comparator.reverseOrder())
                .thenComparing(ScoredCandidate::postId, Comparator.reverseOrder()));
        return scored.stream().map(ScoredCandidate::postId).toList();
    }

    double computeScore(RecommendationCandidate candidate, Map<UUID, Double> preferredTagWeights, Instant now) {
        double engagement = Math.max(0, candidate.likeCount()) * 3.0
                + Math.max(0, candidate.collectCount()) * 4.0
                + Math.max(0, candidate.commentCount()) * 2.0
                + Math.max(0, candidate.ratingCount())
                        * Math.max(0.0, candidate.ratingAvg().doubleValue())
                        * 1.5;

        double ageHours =
                Math.max(0.0, Duration.between(candidate.createdAt(), now).toSeconds() / 3_600.0);
        double hotScore = (engagement + 1.0) / Math.pow(ageHours + GRAVITY_OFFSET_HOURS, TIME_DECAY_EXPONENT);

        double tagAffinity = 0.0;
        if (!preferredTagWeights.isEmpty() && !candidate.tagIds().isEmpty()) {
            for (UUID tagId : candidate.tagIds()) {
                double weight = preferredTagWeights.getOrDefault(tagId, 0.0);
                if (weight > 0.0) {
                    tagAffinity += weight;
                }
            }
        }
        double tagBoost = 1.0 + Math.log1p(tagAffinity) * TAG_BOOST_COEFFICIENT;
        return hotScore * tagBoost;
    }

    private static double actionWeight(ActivityAction action) {
        return switch (action) {
            case POST_COLLECT -> 4.0;
            case POST_LIKE, POST_RATE -> 3.0;
            case COMMENT_CREATE -> 2.0;
            case POST_CREATE -> 1.5;
            case LOGIN -> 0.0;
        };
    }

    private record ScoredCandidate(UUID postId, Instant createdAt, double score) {}
}
