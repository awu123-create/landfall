package com.landfall.module.interaction.internal;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;

@Mapper
interface MyCollectionMapper extends BaseMapper<PostCollectEntity> {

    /** 我收藏的作品（仅公开可读作品）：与 posts 单次 JOIN 取摘要，避免逐条回查。 */
    @org.apache.ibatis.annotations.Select(
            """
            SELECT p.id AS post_id,
                   p.title,
                   p.content,
                   p.post_type,
                   p.created_at,
                   p.like_count,
                   p.collect_count,
                   p.comment_count,
                   c.created_at AS collected_at
            FROM post_collects c
            JOIN posts p ON p.id = c.post_id
            WHERE c.user_id = #{userId}
              AND p.status = 'PUBLISHED'
              AND p.visibility = 'PUBLIC'
            ORDER BY c.created_at DESC, c.id DESC
            LIMIT #{limit} OFFSET #{offset}
            """)
    List<MyCollectedPostRow> selectMyCollections(
            @org.apache.ibatis.annotations.Param("userId") UUID userId,
            @org.apache.ibatis.annotations.Param("offset") long offset,
            @org.apache.ibatis.annotations.Param("limit") int limit);

    @org.apache.ibatis.annotations.Select(
            """
            SELECT COUNT(*)
            FROM post_collects c
            JOIN posts p ON p.id = c.post_id
            WHERE c.user_id = #{userId}
              AND p.status = 'PUBLISHED'
              AND p.visibility = 'PUBLIC'
            """)
    long countMyCollections(@org.apache.ibatis.annotations.Param("userId") UUID userId);

    default boolean isCollected(UUID userId, UUID postId) {
        return selectCount(Wrappers.<PostCollectEntity>lambdaQuery()
                        .eq(PostCollectEntity::getUserId, userId)
                        .eq(PostCollectEntity::getPostId, postId))
                > 0;
    }

    default List<PostCollectEntity> findCollectedByUser(UUID userId, Collection<UUID> postIds) {
        if (postIds.isEmpty()) {
            return List.of();
        }
        return selectList(Wrappers.<PostCollectEntity>lambdaQuery()
                .eq(PostCollectEntity::getUserId, userId)
                .in(PostCollectEntity::getPostId, postIds));
    }
}
