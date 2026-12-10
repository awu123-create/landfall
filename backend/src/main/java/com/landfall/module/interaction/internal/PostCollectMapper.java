package com.landfall.module.interaction.internal;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;

@Mapper
interface PostCollectMapper extends BaseMapper<PostCollectEntity> {

    /** 当前访问者是否已收藏该作品；联合唯一索引直接命中。 */
    default boolean existsCollect(UUID postId, UUID viewerId) {
        return selectCount(Wrappers.<PostCollectEntity>lambdaQuery()
                        .eq(PostCollectEntity::getPostId, postId)
                        .eq(PostCollectEntity::getUserId, viewerId))
                > 0;
    }

    default long countByPost(UUID postId) {
        return selectCount(Wrappers.<PostCollectEntity>lambdaQuery().eq(PostCollectEntity::getPostId, postId));
    }
}
