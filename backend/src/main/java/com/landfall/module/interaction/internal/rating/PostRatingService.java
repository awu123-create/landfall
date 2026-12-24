package com.landfall.module.interaction.internal.rating;

import com.landfall.common.activity.ActivityAction;
import com.landfall.common.activity.ActivityLogRecorder;
import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.common.id.UuidV7Generator;
import com.landfall.common.persistence.TransactionTemplates;
import com.landfall.module.auth.UserWriteGuard;
import com.landfall.module.post.PostCounterView;
import com.landfall.module.post.PostInteractionSupport;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 作品评分：同一用户限评一次、可改分，作者不可自评；可见性鉴权与行锁统一收口
 * {@link PostInteractionSupport}。
 *
 * <p>写事务先锁 {@code posts} 行（{@code FOR NO KEY UPDATE}）再 UPSERT {@code post_ratings}，
 * 同一作品行锁内按明细聚合回写 {@code rating_sum / rating_count / rating_avg}，
 * 并发首次打分互不吞行、改分不丢数。
 */
@Service
public class PostRatingService {

    private static final String UPSERT_RATING_SQL =
            """
            INSERT INTO post_ratings (id, post_id, user_id, score)
            VALUES (?::uuid, ?::uuid, ?::uuid, ?)
            ON CONFLICT (post_id, user_id) DO UPDATE SET score = EXCLUDED.score, updated_at = now()
            """;

    private static final String RATING_AGGREGATE_SQL =
            """
            SELECT COALESCE(SUM(score), 0) AS sum_score, COUNT(*) AS cnt
            FROM post_ratings
            WHERE post_id = ?::uuid
            """;

    private final PostRatingMapper postRatingMapper;
    private final UserWriteGuard userWriteGuard;
    private final PostInteractionSupport postInteractionSupport;
    private final ActivityLogRecorder activityLogRecorder;
    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;
    private final TransactionTemplate readOnlyRepeatableReadTemplate;

    PostRatingService(
            PostRatingMapper postRatingMapper,
            UserWriteGuard userWriteGuard,
            PostInteractionSupport postInteractionSupport,
            ActivityLogRecorder activityLogRecorder,
            JdbcTemplate jdbcTemplate,
            TransactionTemplate transactionTemplate) {
        this.postRatingMapper = postRatingMapper;
        this.userWriteGuard = userWriteGuard;
        this.postInteractionSupport = postInteractionSupport;
        this.activityLogRecorder = activityLogRecorder;
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = transactionTemplate;
        this.readOnlyRepeatableReadTemplate = TransactionTemplates.readOnlyRepeatableRead(transactionTemplate);
    }

    PostRatingStateResp rate(UUID userId, UUID postId, int score) {
        if (score < 1 || score > 5) {
            throw new BusinessException(ErrorCode.RATING_OUT_OF_RANGE);
        }
        transactionTemplate.executeWithoutResult(status -> {
            userWriteGuard.lockActiveActor(userId);
            // 校验 PUBLISHED + canView 并锁 posts 行：不可见作品统一 30001，防探测私密帖。
            UUID authorId = postInteractionSupport.lockInteractablePost(userId, postId);
            if (authorId.equals(userId)) {
                throw new BusinessException(ErrorCode.CANNOT_RATE_OWN_POST);
            }
            boolean firstRating =
                    postRatingMapper.findByPostAndUser(postId, userId).isEmpty();
            jdbcTemplate.update(
                    UPSERT_RATING_SQL,
                    UuidV7Generator.generate().toString(),
                    postId.toString(),
                    userId.toString(),
                    score);
            if (firstRating) {
                // 只在真实首次打分时记活跃流水；改分不重复计数。
                activityLogRecorder.record(userId, ActivityAction.POST_RATE, postId);
            }
            // 行锁保护下按明细聚合回写，杜绝并发首次打分丢数。
            Map<String, Object> aggregate = jdbcTemplate.queryForMap(RATING_AGGREGATE_SQL, postId.toString());
            postInteractionSupport.setRatingAggregate(
                    postId,
                    ((Number) aggregate.get("sum_score")).longValue(),
                    ((Number) aggregate.get("cnt")).longValue());
        });
        return state(userId, postId);
    }

    /** 模块内窄只读查询：返回当前用户对指定作品的评分；未评分时为空。 */
    public Optional<Integer> findUserScore(UUID postId, UUID userId) {
        return postRatingMapper.findByPostAndUser(postId, userId).map(PostRatingEntity::getScore);
    }

    /** 游客可读：不可见作品统一 {@code 30001}；登录时叠加自己的 myScore。 */
    PostRatingStateResp state(UUID viewerId, UUID postId) {
        return readOnlyRepeatableReadTemplate.execute(status -> stateInSnapshot(viewerId, postId));
    }

    private PostRatingStateResp stateInSnapshot(UUID viewerId, UUID postId) {
        PostCounterView counts = postInteractionSupport.requireViewableCounts(viewerId, postId);
        Integer myScore =
                viewerId == null ? null : findUserScore(postId, viewerId).orElse(null);
        return new PostRatingStateResp(
                counts.ratingAvg() == null ? 0.0 : counts.ratingAvg().doubleValue(), counts.ratingCount(), myScore);
    }
}
