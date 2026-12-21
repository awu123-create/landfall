package com.landfall.module.interaction.internal.engagement;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import org.apache.ibatis.annotations.Mapper;

@Mapper
interface PostLikeMapper extends BaseMapper<PostLikeEntity> {

    /** 当前访问者是否已点赞该作品；联合唯一索引直接命中。 */
    default boolean existsLike(UUID postId, UUID viewerId) {
        return selectCount(Wrappers.<PostLikeEntity>lambdaQuery()
                        .eq(PostLikeEntity::getPostId, postId)
                        .eq(PostLikeEntity::getUserId, viewerId))
                > 0;
    }

    default long countByPost(UUID postId) {
        return selectCount(Wrappers.<PostLikeEntity>lambdaQuery().eq(PostLikeEntity::getPostId, postId));
    }

    /** 批量互动状态：一次 IN 查询取当前访问者在这些作品中已点赞的子集。 */
    default java.util.Set<UUID> likedAmong(UUID viewerId, Collection<UUID> postIds) {
        if (postIds.isEmpty()) {
            return java.util.Set.of();
        }
        List<PostLikeEntity> rows = selectList(Wrappers.<PostLikeEntity>lambdaQuery()
                .eq(PostLikeEntity::getUserId, viewerId)
                .in(PostLikeEntity::getPostId, postIds));
        return rows.stream().map(PostLikeEntity::getPostId).collect(Collectors.toUnmodifiableSet());
    }
}
