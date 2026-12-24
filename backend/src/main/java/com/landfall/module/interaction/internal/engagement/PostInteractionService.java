package com.landfall.module.interaction.internal.engagement;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.landfall.common.activity.ActivityAction;
import com.landfall.common.activity.ActivityLogRecorder;
import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.common.id.UuidV7Generator;
import com.landfall.common.persistence.TransactionTemplates;
import com.landfall.module.auth.UserWriteGuard;
import com.landfall.module.post.PostCounterView;
import com.landfall.module.post.PostInteractionSupport;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 作品点赞与收藏：幂等写入 + 可见性鉴权统一收口 {@link PostInteractionSupport}。
 *
 * <p>写事务先锁活操作者再锁作品行（{@code FOR NO KEY UPDATE}），在行锁保护下执行
 * {@code ON CONFLICT DO NOTHING} 幂等写入，并发重复点击不依赖唯一约束异常回滚；
 * 不可见或不可互动的作品统一抛 {@code 30001}，防借响应计数探测私密帖。
 */
@Service
class PostInteractionService {

    private final PostLikeMapper postLikeMapper;
    private final PostCollectMapper postCollectMapper;
    private final UserWriteGuard userWriteGuard;
    private final PostInteractionSupport postInteractionSupport;
    private final ActivityLogRecorder activityLogRecorder;
    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;
    private final TransactionTemplate readOnlyRepeatableReadTemplate;

    PostInteractionService(
            PostLikeMapper postLikeMapper,
            PostCollectMapper postCollectMapper,
            UserWriteGuard userWriteGuard,
            PostInteractionSupport postInteractionSupport,
            ActivityLogRecorder activityLogRecorder,
            JdbcTemplate jdbcTemplate,
            TransactionTemplate transactionTemplate) {
        this.postLikeMapper = postLikeMapper;
        this.postCollectMapper = postCollectMapper;
        this.userWriteGuard = userWriteGuard;
        this.postInteractionSupport = postInteractionSupport;
        this.activityLogRecorder = activityLogRecorder;
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = transactionTemplate;
        this.readOnlyRepeatableReadTemplate = TransactionTemplates.readOnlyRepeatableRead(transactionTemplate);
    }

    PostInteractionStateResp like(UUID userId, UUID postId) {
        insertIgnoringDuplicate(userId, postId, "post_likes", true);
        return state(userId, postId);
    }

    PostInteractionStateResp collect(UUID userId, UUID postId) {
        insertIgnoringDuplicate(userId, postId, "post_collects", false);
        return state(userId, postId);
    }

    PostInteractionStateResp unlike(UUID userId, UUID postId) {
        transactionTemplate.executeWithoutResult(status -> {
            userWriteGuard.lockActiveActor(userId);
            // 不可互动作品（下架/已删/私密/非互关好友帖）统一 30001，防借响应计数探测。
            postInteractionSupport.lockInteractablePost(userId, postId);
            int removed = postLikeMapper.delete(Wrappers.<PostLikeEntity>lambdaQuery()
                    .eq(PostLikeEntity::getPostId, postId)
                    .eq(PostLikeEntity::getUserId, userId));
            if (removed > 0) {
                postInteractionSupport.addLikeCount(postId, -1);
            }
        });
        return state(userId, postId);
    }

    /**
     * 取消收藏（已决方案 A）：允许本人清理已失效收藏且零隐私泄漏。
     *
     * <p>作品仍可互动时返回真实状态；作品已转私密/下架/删除时，本人有收藏行则返回脱敏零值，
     * 外人盲打一律 {@code 30001}，不泄漏作品真实计数。
     */
    PostInteractionStateResp uncollect(UUID userId, UUID postId) {
        boolean[] interactable = new boolean[1];
        transactionTemplate.executeWithoutResult(status -> {
            userWriteGuard.lockActiveActor(userId);
            interactable[0] = postInteractionSupport.lockPostForCollectRemoval(userId, postId);
            int removed = postCollectMapper.delete(Wrappers.<PostCollectEntity>lambdaQuery()
                    .eq(PostCollectEntity::getPostId, postId)
                    .eq(PostCollectEntity::getUserId, userId));
            if (removed > 0) {
                postInteractionSupport.addCollectCount(postId, -1);
            } else if (!interactable[0]) {
                // 外人盲打无收藏行且作品不可见：与不可见作品同响应，不泄漏存在性。
                throw new BusinessException(ErrorCode.POST_NOT_FOUND);
            }
        });
        if (!interactable[0]) {
            // 本人清理已失效收藏：返回脱敏零值，不回查作品真实计数。
            return new PostInteractionStateResp(false, 0L, false, 0L);
        }
        return state(userId, postId);
    }

    /** 游客可读的互动状态：不可见作品统一 {@code 30001}。 */
    PostInteractionStateResp state(UUID viewerId, UUID postId) {
        return readOnlyRepeatableReadTemplate.execute(status -> stateInSnapshot(viewerId, postId));
    }

    private PostInteractionStateResp stateInSnapshot(UUID viewerId, UUID postId) {
        PostCounterView counts = postInteractionSupport.requireViewableCounts(viewerId, postId);
        boolean liked = viewerId != null && postLikeMapper.existsLike(postId, viewerId);
        boolean collected = viewerId != null && postCollectMapper.existsCollect(postId, viewerId);
        return new PostInteractionStateResp(liked, counts.likeCount(), collected, counts.collectCount());
    }

    /**
     * 批量互动状态：只返回当前访问者可见的作品项，不可见作品静默过滤。
     */
    List<BatchInteractionStateResp> batchStates(UUID viewerId, List<UUID> postIds) {
        return readOnlyRepeatableReadTemplate.execute(status -> batchStatesInSnapshot(viewerId, postIds));
    }

    private List<BatchInteractionStateResp> batchStatesInSnapshot(UUID viewerId, List<UUID> postIds) {
        if (postIds.isEmpty()) {
            return List.of();
        }
        Map<UUID, PostCounterView> viewable = postInteractionSupport.findViewableCounts(viewerId, postIds);
        if (viewable.isEmpty()) {
            return List.of();
        }
        Set<UUID> liked = viewerId == null ? Set.of() : postLikeMapper.likedAmong(viewerId, viewable.keySet());
        Set<UUID> collected =
                viewerId == null ? Set.of() : postCollectMapper.collectedAmong(viewerId, viewable.keySet());
        List<BatchInteractionStateResp> items = new ArrayList<>(viewable.size());
        for (Map.Entry<UUID, PostCounterView> entry : viewable.entrySet()) {
            PostCounterView counts = entry.getValue();
            items.add(new BatchInteractionStateResp(
                    entry.getKey(),
                    liked.contains(entry.getKey()),
                    counts.likeCount(),
                    collected.contains(entry.getKey()),
                    counts.collectCount()));
        }
        return items;
    }

    private void insertIgnoringDuplicate(UUID userId, UUID postId, String table, boolean like) {
        transactionTemplate.executeWithoutResult(status -> {
            userWriteGuard.lockActiveActor(userId);
            postInteractionSupport.lockInteractablePost(userId, postId);
            int rows = jdbcTemplate.update(
                    "INSERT INTO " + table + " (id, post_id, user_id) VALUES (?::uuid, ?::uuid, ?::uuid) "
                            + "ON CONFLICT (post_id, user_id) DO NOTHING",
                    UuidV7Generator.generate().toString(),
                    postId.toString(),
                    userId.toString());
            if (rows == 1) {
                if (like) {
                    postInteractionSupport.addLikeCount(postId, 1);
                    activityLogRecorder.record(userId, ActivityAction.POST_LIKE, postId);
                } else {
                    postInteractionSupport.addCollectCount(postId, 1);
                    activityLogRecorder.record(userId, ActivityAction.POST_COLLECT, postId);
                }
            }
        });
    }
}
