package com.landfall.module.interaction.internal;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import java.util.UUID;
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
}
