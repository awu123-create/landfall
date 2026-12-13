package com.landfall.module.social.internal;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
interface UserFollowMapper extends BaseMapper<UserFollowEntity> {

    /** 单向关注是否存在；双向同时存在即构成 MutualFollow。 */
    default boolean existsFollow(UUID followerId, UUID followeeId) {
        return selectCount(Wrappers.<UserFollowEntity>lambdaQuery()
                        .eq(UserFollowEntity::getFollowerId, followerId)
                        .eq(UserFollowEntity::getFolloweeId, followeeId))
                > 0;
    }

    default long countFollowers(UUID followeeId) {
        return selectCount(Wrappers.<UserFollowEntity>lambdaQuery().eq(UserFollowEntity::getFolloweeId, followeeId));
    }

    default long countFollowing(UUID followerId) {
        return selectCount(Wrappers.<UserFollowEntity>lambdaQuery().eq(UserFollowEntity::getFollowerId, followerId));
    }

    /** 按关注时间倒序分页取粉丝 id（关注我的人），供主页粉丝列表批量组装。 */
    @Select(
            """
            SELECT follower_id
            FROM user_follows
            WHERE followee_id = #{followeeId}
            ORDER BY created_at DESC, id DESC
            LIMIT #{limit} OFFSET #{offset}
            """)
    List<UUID> selectFollowerIds(
            @Param("followeeId") UUID followeeId, @Param("offset") long offset, @Param("limit") int limit);

    /** 按关注时间倒序分页取关注 id（我关注的人）。 */
    @Select(
            """
            SELECT followee_id
            FROM user_follows
            WHERE follower_id = #{followerId}
            ORDER BY created_at DESC, id DESC
            LIMIT #{limit} OFFSET #{offset}
            """)
    List<UUID> selectFollowingIds(
            @Param("followerId") UUID followerId, @Param("offset") long offset, @Param("limit") int limit);

    /** All user ids the given follower follows (author set for the following feed); unpaged. */
    default Set<UUID> selectAllFollowed(UUID followerId) {
        return selectList(Wrappers.<UserFollowEntity>lambdaQuery()
                        .select(UserFollowEntity::getFolloweeId)
                        .eq(UserFollowEntity::getFollowerId, followerId))
                .stream()
                .map(UserFollowEntity::getFolloweeId)
                .collect(Collectors.toUnmodifiableSet());
    }

    /** 与指定用户双向互关的全部好友 ID（单条索引自连接）。 */
    @Select(
            """
            SELECT f1.followee_id
            FROM user_follows f1
            JOIN user_follows f2
              ON f2.follower_id = f1.followee_id
             AND f2.followee_id = f1.follower_id
            WHERE f1.follower_id = #{viewerId}
            """)
    Set<UUID> selectMutualFollowIds(@Param("viewerId") UUID viewerId);

    /** 访问者已关注的 id 子集：用于列表行内 following 状态，一次批量查询避免逐行查库。 */
    default Set<UUID> selectFollowedAmong(UUID followerId, Collection<UUID> followeeIds) {
        if (followeeIds.isEmpty()) {
            return Set.of();
        }
        return selectList(Wrappers.<UserFollowEntity>lambdaQuery()
                        .select(UserFollowEntity::getFolloweeId)
                        .eq(UserFollowEntity::getFollowerId, followerId)
                        .in(UserFollowEntity::getFolloweeId, followeeIds))
                .stream()
                .map(UserFollowEntity::getFolloweeId)
                .collect(Collectors.toUnmodifiableSet());
    }

    /** 访问者的粉丝 id 子集：与 following 交集即列表行内 mutualFollow 状态。 */
    default Set<UUID> selectFollowersAmong(UUID followeeId, Collection<UUID> followerIds) {
        if (followerIds.isEmpty()) {
            return Set.of();
        }
        return selectList(Wrappers.<UserFollowEntity>lambdaQuery()
                        .select(UserFollowEntity::getFollowerId)
                        .eq(UserFollowEntity::getFolloweeId, followeeId)
                        .in(UserFollowEntity::getFollowerId, followerIds))
                .stream()
                .map(UserFollowEntity::getFollowerId)
                .collect(Collectors.toUnmodifiableSet());
    }
}
