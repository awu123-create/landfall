package com.landfall.module.interaction.internal;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.landfall.common.activity.ActivityAction;
import com.landfall.common.activity.ActivityLogRecorder;
import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 作品点赞与收藏：幂等写入，同时维护 {@code posts} 的互动计数冗余列。
 *
 * <p>并发重复点击由 {@code (post_id, user_id)} 联合唯一约束拦截，捕获唯一冲突后按幂等成功返回；
 * 目标作品不存在时外键约束拒绝写入，对外映射为 {@code 404 / 30001}（作品不存在或无权查看）。
 */
@Service
class PostInteractionService {

    private final PostLikeMapper postLikeMapper;
    private final PostCollectMapper postCollectMapper;
    private final PostCounterMapper postCounterMapper;
    private final PostInteractionCountMapper postInteractionCountMapper;
    private final ActivityLogRecorder activityLogRecorder;
    private final TransactionTemplate transactionTemplate;

    PostInteractionService(
            PostLikeMapper postLikeMapper,
            PostCollectMapper postCollectMapper,
            PostCounterMapper postCounterMapper,
            PostInteractionCountMapper postInteractionCountMapper,
            ActivityLogRecorder activityLogRecorder,
            TransactionTemplate transactionTemplate) {
        this.postLikeMapper = postLikeMapper;
        this.postCollectMapper = postCollectMapper;
        this.postCounterMapper = postCounterMapper;
        this.postInteractionCountMapper = postInteractionCountMapper;
        this.activityLogRecorder = activityLogRecorder;
        this.transactionTemplate = transactionTemplate;
    }

    PostInteractionStateResp like(UUID userId, UUID postId) {
        insertIgnoringDuplicate(userId, postId, ActivityAction.POST_LIKE, true);
        return state(userId, postId);
    }

    PostInteractionStateResp unlike(UUID userId, UUID postId) {
        transactionTemplate.executeWithoutResult(status -> {
            int removed = postLikeMapper.delete(Wrappers.<PostLikeEntity>lambdaQuery()
                    .eq(PostLikeEntity::getPostId, postId)
                    .eq(PostLikeEntity::getUserId, userId));
            if (removed > 0) {
                postCounterMapper.addLikeCount(postId, -1);
            }
        });
        return state(userId, postId);
    }

    PostInteractionStateResp collect(UUID userId, UUID postId) {
        insertIgnoringDuplicate(userId, postId, ActivityAction.POST_COLLECT, false);
        return state(userId, postId);
    }

    PostInteractionStateResp uncollect(UUID userId, UUID postId) {
        transactionTemplate.executeWithoutResult(status -> {
            int removed = postCollectMapper.delete(Wrappers.<PostCollectEntity>lambdaQuery()
                    .eq(PostCollectEntity::getPostId, postId)
                    .eq(PostCollectEntity::getUserId, userId));
            if (removed > 0) {
                postCounterMapper.addCollectCount(postId, -1);
            }
        });
        return state(userId, postId);
    }

    /** 游客可读：未登录时 liked / collected 恒为 false，仅返回公开计数。 */
    PostInteractionStateResp state(UUID viewerId, UUID postId) {
        boolean liked = viewerId != null && postLikeMapper.existsLike(postId, viewerId);
        boolean collected = viewerId != null && postCollectMapper.existsCollect(postId, viewerId);
        return new PostInteractionStateResp(
                liked, postLikeMapper.countByPost(postId), collected, postCollectMapper.countByPost(postId));
    }

    /**
     * 批量互动状态：列表页/卡片页一次拿多作品赞藏状态。
     *
     * <p>三条 IN 查询（点赞子集、收藏子集、计数快照）拼装，互动记录缺失的作品按 0/false 返回。
     */
    List<BatchInteractionStateResp> batchStates(UUID viewerId, List<UUID> postIds) {
        if (postIds.isEmpty()) {
            return List.of();
        }
        java.util.Set<UUID> liked =
                viewerId == null ? java.util.Set.of() : postLikeMapper.likedAmong(viewerId, postIds);
        java.util.Set<UUID> collected =
                viewerId == null ? java.util.Set.of() : postCollectMapper.collectedAmong(viewerId, postIds);
        return postInteractionCountMapper.selectCounts(postIds).stream()
                .map(row -> new BatchInteractionStateResp(
                        row.postId(),
                        liked.contains(row.postId()),
                        row.likeCount(),
                        collected.contains(row.postId()),
                        row.collectCount()))
                .toList();
    }

    private void insertIgnoringDuplicate(UUID userId, UUID postId, ActivityAction action, boolean like) {
        try {
            transactionTemplate.executeWithoutResult(status -> {
                int rows = like
                        ? postLikeMapper.insert(PostLikeEntity.of(postId, userId))
                        : postCollectMapper.insert(PostCollectEntity.of(postId, userId));
                if (rows > 0) {
                    if (like) {
                        postCounterMapper.addLikeCount(postId, 1);
                    } else {
                        postCounterMapper.addCollectCount(postId, 1);
                    }
                    // 只在真实新增时记录活跃流水；幂等重复点击不重复计数。
                    activityLogRecorder.record(userId, action, postId);
                }
            });
        } catch (DuplicateKeyException ex) {
            // 已点赞/已收藏与本次写入等价，按幂等成功处理。
        } catch (DataIntegrityViolationException ex) {
            // 外键失败 = 目标作品不存在（作品可见性校验由包 2 PostAccessPolicy 负责）。
            throw new BusinessException(ErrorCode.POST_NOT_FOUND);
        }
    }
}
