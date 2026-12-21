package com.landfall.module.interaction.internal.engagement;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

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

    /** 批量互动状态：一次 IN 查询取当前访问者在这些作品中已收藏的子集。 */
    default java.util.Set<UUID> collectedAmong(UUID viewerId, Collection<UUID> postIds) {
        if (postIds.isEmpty()) {
            return java.util.Set.of();
        }
        List<PostCollectEntity> rows = selectList(Wrappers.<PostCollectEntity>lambdaQuery()
                .eq(PostCollectEntity::getUserId, viewerId)
                .in(PostCollectEntity::getPostId, postIds));
        return rows.stream().map(PostCollectEntity::getPostId).collect(Collectors.toUnmodifiableSet());
    }

    /** 我的收藏分页行：仅本人收藏时间序，作品可见性由 PostInteractionSupport 批量判定。 */
    @Select(
            """
            SELECT post_id, created_at
            FROM post_collects
            WHERE user_id = #{userId}
            ORDER BY created_at DESC, id DESC
            LIMIT #{limit} OFFSET #{offset}
            """)
    List<CollectedAtRow> selectPageByUser(
            @Param("userId") UUID userId, @Param("offset") long offset, @Param("limit") int limit);

    default long countByUser(UUID userId) {
        return selectCount(Wrappers.<PostCollectEntity>lambdaQuery().eq(PostCollectEntity::getUserId, userId));
    }

    /** 收藏行投影（postId + collectedAt）：仅模块内「我的收藏」分页组装使用。 */
    record CollectedAtRow(UUID postId, java.time.OffsetDateTime collectedAt) {}
}
