package com.landfall.module.interaction.internal;

import com.landfall.common.activity.ActivityAction;
import com.landfall.common.activity.ActivityLogRecorder;
import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 作品评分：同一用户限评一次、可改分，作者不可自评；均分/人数按明细重算。
 */
@Service
class PostRatingService {

    private final PostRatingMapper postRatingMapper;
    private final PostCounterMapper postCounterMapper;
    private final ActivityLogRecorder activityLogRecorder;
    private final TransactionTemplate transactionTemplate;

    PostRatingService(
            PostRatingMapper postRatingMapper,
            PostCounterMapper postCounterMapper,
            ActivityLogRecorder activityLogRecorder,
            TransactionTemplate transactionTemplate) {
        this.postRatingMapper = postRatingMapper;
        this.postCounterMapper = postCounterMapper;
        this.activityLogRecorder = activityLogRecorder;
        this.transactionTemplate = transactionTemplate;
    }

    PostRatingStateResp rate(UUID userId, UUID postId, int score) {
        if (score < 1 || score > 5) {
            throw new BusinessException(ErrorCode.RATING_OUT_OF_RANGE);
        }
        UUID authorId = postCounterMapper.selectInteractableAuthorId(postId);
        if (authorId == null) {
            throw new BusinessException(ErrorCode.POST_NOT_FOUND);
        }
        if (authorId.equals(userId)) {
            throw new BusinessException(ErrorCode.CANNOT_RATE_OWN_POST);
        }
        try {
            transactionTemplate.executeWithoutResult(status -> {
                PostRatingEntity existing =
                        postRatingMapper.findByPostAndUser(postId, userId).orElse(null);
                if (existing == null) {
                    postRatingMapper.insert(PostRatingEntity.of(postId, userId, score));
                    activityLogRecorder.record(userId, ActivityAction.POST_RATE, postId);
                } else if (!Integer.valueOf(score).equals(existing.getScore())) {
                    existing.setScore(score);
                    postRatingMapper.updateById(existing);
                }
                // 首次评分与改分都要重算聚合，保证 posts.rating_avg / rating_count 与明细一致。
                postCounterMapper.refreshRatingAggregates(postId);
            });
        } catch (DuplicateKeyException ex) {
            // 并发首次打分撞唯一约束：按改分处理，避免重复记录。
            transactionTemplate.executeWithoutResult(status -> {
                postRatingMapper.findByPostAndUser(postId, userId).ifPresent(existing -> {
                    existing.setScore(score);
                    postRatingMapper.updateById(existing);
                });
                postCounterMapper.refreshRatingAggregates(postId);
            });
        }
        return state(userId, postId);
    }

    /** 游客可读：未登录时 myScore 为 null，仅返回公开均分与人数。 */
    PostRatingStateResp state(UUID viewerId, UUID postId) {
        Integer myScore = viewerId == null
                ? null
                : postRatingMapper
                        .findByPostAndUser(postId, viewerId)
                        .map(PostRatingEntity::getScore)
                        .orElse(null);
        Double avg = postCounterMapper.selectRatingAvg(postId);
        Long count = postCounterMapper.selectRatingCount(postId);
        return new PostRatingStateResp(avg == null ? 0.0 : avg, count == null ? 0L : count, myScore);
    }
}
