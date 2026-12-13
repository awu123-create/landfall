package com.landfall.module.social;

import java.util.Collection;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.BiPredicate;
import java.util.function.Function;

/**
 * 供全组业务模块查询关注关系的公开门面。
 *
 * <p>作品的 {@code FRIENDS}（仅互关好友可见）可见性、关注流作者集合、详情页作者关注状态都依赖该门面；
 * 调用方不能跨模块读取 {@code user_follows} 表，统一从本类查询，避免逐行查库。</p>
 *
 * <p>关注与互关都实时读双向记录计算，不依赖 {@code is_mutual} 冗余列。</p>
 */
public class MutualFollowDirectory {

    private final BiFunction<UUID, Collection<UUID>, Set<UUID>> mutualLookup;
    private final BiPredicate<UUID, UUID> followLookup;
    private final Function<UUID, Set<UUID>> followingLookup;
    private final Function<UUID, Set<UUID>> allMutualLookup;

    public MutualFollowDirectory(
            BiFunction<UUID, Collection<UUID>, Set<UUID>> mutualLookup,
            BiPredicate<UUID, UUID> followLookup,
            Function<UUID, Set<UUID>> followingLookup) {
        this(mutualLookup, followLookup, followingLookup, null);
    }

    public MutualFollowDirectory(
            BiFunction<UUID, Collection<UUID>, Set<UUID>> mutualLookup,
            BiPredicate<UUID, UUID> followLookup,
            Function<UUID, Set<UUID>> followingLookup,
            Function<UUID, Set<UUID>> allMutualLookup) {
        this.mutualLookup = Objects.requireNonNull(mutualLookup, "mutualLookup must not be null");
        this.followLookup = Objects.requireNonNull(followLookup, "followLookup must not be null");
        this.followingLookup = Objects.requireNonNull(followingLookup, "followingLookup must not be null");
        this.allMutualLookup = allMutualLookup;
    }

    /**
     * 返回候选用户中与 {@code viewerId} 互相关注的子集；游客（{@code viewerId} 为 null）或空候选返回空集。
     */
    public Set<UUID> findMutualFollows(UUID viewerId, Collection<UUID> candidateUserIds) {
        Objects.requireNonNull(candidateUserIds, "candidateUserIds must not be null");
        if (viewerId == null || candidateUserIds.isEmpty()) {
            return Set.of();
        }
        return Set.copyOf(mutualLookup.apply(viewerId, Set.copyOf(candidateUserIds)));
    }

    /**
     * 返回与 {@code viewerId} 互相关注的全部好友用户 ID（单条索引自连接，消除全库扫描 {@code FRIENDS} 作者）；游客返回空集。
     */
    public Set<UUID> findMutualFollowUserIds(UUID viewerId) {
        if (viewerId == null) {
            return Set.of();
        }
        if (allMutualLookup != null) {
            return Set.copyOf(allMutualLookup.apply(viewerId));
        }
        return findMutualFollows(viewerId, findFollowingUserIds(viewerId));
    }

    /**
     * 单对互关判定（详情页聚合用）；任一为空或两者相同均返回 {@code false}。
     */
    public boolean isMutualFollow(UUID viewerId, UUID targetUserId) {
        if (viewerId == null || targetUserId == null || viewerId.equals(targetUserId)) {
            return false;
        }
        return findMutualFollows(viewerId, Set.of(targetUserId)).contains(targetUserId);
    }

    /**
     * 单向关注判定：{@code viewerId} 是否关注了 {@code targetUserId}。
     *
     * <p>关注按钮需要区分「已关注」与「关注」，详情页的 {@code followingAuthor} 也用它；
     * 任一为空或自己与自己返回 {@code false}。</p>
     */
    public boolean isFollowing(UUID viewerId, UUID targetUserId) {
        if (viewerId == null || targetUserId == null || viewerId.equals(targetUserId)) {
            return false;
        }
        return followLookup.test(viewerId, targetUserId);
    }

    /**
     * {@code viewerId} 关注的全部用户 id（关注流作者集合）；游客返回空集。
     */
    public Set<UUID> findFollowingUserIds(UUID viewerId) {
        if (viewerId == null) {
            return Set.of();
        }
        return Set.copyOf(followingLookup.apply(viewerId));
    }
}
