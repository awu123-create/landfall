package com.landfall.module.interaction.internal.rating;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import java.util.Optional;
import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface PostRatingMapper extends BaseMapper<PostRatingEntity> {

    /** 当前访问者对某作品的评分记录；唯一索引直接命中。 */
    default Optional<PostRatingEntity> findByPostAndUser(UUID postId, UUID userId) {
        return Optional.ofNullable(selectOne(Wrappers.<PostRatingEntity>lambdaQuery()
                .eq(PostRatingEntity::getPostId, postId)
                .eq(PostRatingEntity::getUserId, userId)));
    }
}
