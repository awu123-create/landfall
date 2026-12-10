package com.landfall.module.recommendation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.landfall.common.activity.ActivityAction;
import com.landfall.common.activity.ActivityLogQuery;
import com.landfall.common.activity.UserPostActivity;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PostRecommendationRankerTest {

    private static final Instant NOW = Instant.parse("2026-12-08T08:00:00Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    @Test
    void loadUserInteractedPostWeights_returnsEmptyWithoutQueryingForGuest() {
        ActivityLogQuery activityLogQuery = mock(ActivityLogQuery.class);
        PostRecommendationRanker ranker = new PostRecommendationRanker(activityLogQuery, FIXED_CLOCK);

        assertEquals(Map.of(), ranker.loadUserInteractedPostWeights(null));
        verifyNoInteractions(activityLogQuery);
    }

    @Test
    void loadUserInteractedPostWeights_appliesActionWeightsAndRecencyDecay() {
        ActivityLogQuery activityLogQuery = mock(ActivityLogQuery.class);
        UUID viewerId = UUID.fromString("01960000-0000-7000-8000-000000000001");
        UUID recentPostId = UUID.fromString("01960000-0000-7000-8000-000000000010");
        UUID olderPostId = UUID.fromString("01960000-0000-7000-8000-000000000011");

        when(activityLogQuery.findRecentPostActivities(any(), any(), anyInt()))
                .thenReturn(List.of(
                        new UserPostActivity(recentPostId, ActivityAction.POST_COLLECT, NOW),
                        new UserPostActivity(recentPostId, ActivityAction.POST_LIKE, NOW),
                        new UserPostActivity(olderPostId, ActivityAction.POST_COLLECT, NOW.minus(Duration.ofDays(7))),
                        new UserPostActivity(olderPostId, ActivityAction.LOGIN, NOW)));

        PostRecommendationRanker ranker = new PostRecommendationRanker(activityLogQuery, FIXED_CLOCK);
        Map<UUID, Double> weights = ranker.loadUserInteractedPostWeights(viewerId);

        verify(activityLogQuery)
                .findRecentPostActivities(
                        viewerId,
                        NOW.minus(PostRecommendationRanker.ACTIVITY_LOOKBACK),
                        PostRecommendationRanker.RECENT_ACTIVITY_LIMIT);
        assertEquals(7.0, weights.get(recentPostId), 1e-6);
        assertEquals(2.0, weights.get(olderPostId), 1e-6);
    }

    @Test
    void rank_ordersByEngagementAndTimeDecayForColdStartOrGuest() {
        PostRecommendationRanker ranker = new PostRecommendationRanker(mock(ActivityLogQuery.class), FIXED_CLOCK);

        UUID recentHot = UUID.fromString("01960000-0000-7000-8000-000000000101");
        UUID recentFresh = UUID.fromString("01960000-0000-7000-8000-000000000102");
        UUID staleModerate = UUID.fromString("01960000-0000-7000-8000-000000000103");

        List<RecommendationCandidate> candidates = List.of(
                new RecommendationCandidate(
                        staleModerate, 5, 2, 0, 0, BigDecimal.ZERO, NOW.minus(Duration.ofDays(10)), Set.of()),
                new RecommendationCandidate(
                        recentFresh, 0, 0, 0, 0, BigDecimal.ZERO, NOW.minus(Duration.ofHours(1)), Set.of()),
                new RecommendationCandidate(
                        recentHot, 8, 3, 2, 4, new BigDecimal("4.80"), NOW.minus(Duration.ofHours(1)), Set.of()));

        List<UUID> ranked = ranker.rank(candidates, Map.of());

        assertEquals(List.of(recentHot, recentFresh, staleModerate), ranked);
    }

    @Test
    void rank_boostsCandidatesMatchingUserPreferredTags() {
        PostRecommendationRanker ranker = new PostRecommendationRanker(mock(ActivityLogQuery.class), FIXED_CLOCK);

        UUID photoTag = UUID.fromString("01960000-0000-7000-8000-000000000201");
        UUID foodTag = UUID.fromString("01960000-0000-7000-8000-000000000202");
        UUID photoPost = UUID.fromString("01960000-0000-7000-8000-000000000301");
        UUID foodPost = UUID.fromString("01960000-0000-7000-8000-000000000302");

        Instant oneHourAgo = NOW.minus(Duration.ofHours(1));
        List<RecommendationCandidate> candidates = List.of(
                new RecommendationCandidate(photoPost, 1, 0, 0, 0, BigDecimal.ZERO, oneHourAgo, Set.of(photoTag)),
                new RecommendationCandidate(foodPost, 3, 0, 0, 0, BigDecimal.ZERO, oneHourAgo, Set.of(foodTag)));

        // 无标签偏好时按纯热度：foodPost(3 赞) > photoPost(1 赞)
        assertEquals(List.of(foodPost, photoPost), ranker.rank(candidates, Map.of()));

        // 注入摄影标签偏好后：photoPost 跃升至首位
        assertEquals(List.of(photoPost, foodPost), ranker.rank(candidates, Map.of(photoTag, 7.0)));
    }

    @Test
    void rank_usesDeterministicCreatedAtAndPostIdTieBreaker() {
        PostRecommendationRanker ranker = new PostRecommendationRanker(mock(ActivityLogQuery.class), FIXED_CLOCK);

        UUID lowerId = UUID.fromString("01960000-0000-7000-8000-000000000401");
        UUID higherId = UUID.fromString("01960000-0000-7000-8000-000000000402");
        Instant sameTime = NOW.minus(Duration.ofHours(2));

        List<RecommendationCandidate> candidates = List.of(
                new RecommendationCandidate(lowerId, 2, 0, 0, 0, BigDecimal.ZERO, sameTime, Set.of()),
                new RecommendationCandidate(higherId, 2, 0, 0, 0, BigDecimal.ZERO, sameTime, Set.of()));

        assertEquals(List.of(higherId, lowerId), ranker.rank(candidates, Map.of()));
        assertTrue(ranker.rank(List.of(), Map.of()).isEmpty());
    }
}
