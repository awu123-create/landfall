package com.landfall.module.social;

import java.util.Collection;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiFunction;

/**
 * 供全组业务模块查询「互关好友」的公开门面。
 *
 * <p>作品的 {@code FRIENDS}（仅互关好友可见）可见性、详情页作者关注状态、列表批量状态都依赖该门面；
 * 调用方不能跨模块读取 {@code user_follows} 表，统一从本类按批查询，避免逐行查库。</p>
 *
 * <p>互关判定不读冗余列：由 {@code module.social.internal} 用双向记录实时计算（{@code EXISTS} 语义）。</p>
 */
public class MutualFollowDirectory {

    private final BiFunction<UUID, Collection<UUID>, Set<UUID>> mutualLookup;

    public MutualFollowDirectory(BiFunction<UUID, Collection<UUID>, Set<UUID>> mutualLookup) {
        this.mutualLookup = Objects.requireNonNull(mutualLookup, "mutualLookup must not be null");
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
     * 单对互关判定（详情页聚合用）；任一为空或两者相同均返回 {@code false}。
     */
    public boolean isMutualFollow(UUID viewerId, UUID targetUserId) {
        if (viewerId == null || targetUserId == null || viewerId.equals(targetUserId)) {
            return false;
        }
        return findMutualFollows(viewerId, Set.of(targetUserId)).contains(targetUserId);
    }
}
