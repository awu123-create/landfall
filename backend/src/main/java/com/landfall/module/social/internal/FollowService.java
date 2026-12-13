package com.landfall.module.social.internal;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.common.id.UuidV7Generator;
import com.landfall.module.auth.UserWriteGuard;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 关注/取关写入：单向记录幂等写入，互关状态实时由双向记录判定。
 *
 * <p>写事务先经 {@link UserWriteGuard} 对操作者与目标用户加 {@code sys_user FOR SHARE} 共享锁，
 * 与后台软删用户的 {@code FOR UPDATE} 互斥，封死软删并发期间回写孤儿关注的竞态窗口；
 * 幂等写入用 {@code ON CONFLICT DO NOTHING} 在同一事务内完成，不依赖唯一约束异常回滚。
 */
@Service
class FollowService {

    private final UserFollowMapper userFollowMapper;
    private final UserWriteGuard userWriteGuard;
    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;

    FollowService(
            UserFollowMapper userFollowMapper,
            UserWriteGuard userWriteGuard,
            JdbcTemplate jdbcTemplate,
            TransactionTemplate transactionTemplate) {
        this.userFollowMapper = userFollowMapper;
        this.userWriteGuard = userWriteGuard;
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = transactionTemplate;
    }

    FollowStateResp follow(UUID viewerId, UUID targetUserId) {
        if (viewerId.equals(targetUserId)) {
            throw new BusinessException(ErrorCode.CANNOT_FOLLOW_SELF);
        }
        transactionTemplate.executeWithoutResult(status -> {
            // 软删并发防护：目标不存在或已软删在锁内抛 50002，不再依赖写前单独查用户。
            userWriteGuard.lockActiveActorAndTarget(viewerId, targetUserId);
            // 并发重复关注不打断当前事务：唯一约束冲突按「已存在」幂等处理。
            jdbcTemplate.update(
                    """
                    INSERT INTO user_follows (id, follower_id, followee_id)
                    VALUES (?::uuid, ?::uuid, ?::uuid)
                    ON CONFLICT (follower_id, followee_id) DO NOTHING
                    """,
                    UuidV7Generator.generate().toString(),
                    viewerId.toString(),
                    targetUserId.toString());
        });
        return currentState(viewerId, targetUserId);
    }

    FollowStateResp unfollow(UUID viewerId, UUID targetUserId) {
        transactionTemplate.executeWithoutResult(status -> {
            userWriteGuard.lockActiveActorAndTarget(viewerId, targetUserId);
            userFollowMapper.delete(Wrappers.<UserFollowEntity>lambdaQuery()
                    .eq(UserFollowEntity::getFollowerId, viewerId)
                    .eq(UserFollowEntity::getFolloweeId, targetUserId));
        });
        return currentState(viewerId, targetUserId);
    }

    private FollowStateResp currentState(UUID viewerId, UUID targetUserId) {
        boolean following = userFollowMapper.existsFollow(viewerId, targetUserId);
        boolean mutualFollow = following && userFollowMapper.existsFollow(targetUserId, viewerId);
        return new FollowStateResp(following, mutualFollow, userFollowMapper.countFollowers(targetUserId));
    }
}
