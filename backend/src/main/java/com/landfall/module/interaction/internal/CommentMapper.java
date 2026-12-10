package com.landfall.module.interaction.internal;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
interface CommentMapper extends BaseMapper<CommentEntity> {

    /** 一级评论分页（未删除，时间倒序）。 */
    default List<CommentEntity> selectRoots(UUID postId, long offset, int limit) {
        return selectList(Wrappers.<CommentEntity>lambdaQuery()
                .eq(CommentEntity::getPostId, postId)
                .isNull(CommentEntity::getRootId)
                .ne(CommentEntity::getStatus, "DELETED")
                .orderByDesc(CommentEntity::getCreatedAt)
                .orderByDesc(CommentEntity::getId)
                .last("LIMIT " + limit + " OFFSET " + offset));
    }

    default long countRoots(UUID postId) {
        return selectCount(Wrappers.<CommentEntity>lambdaQuery()
                .eq(CommentEntity::getPostId, postId)
                .isNull(CommentEntity::getRootId)
                .ne(CommentEntity::getStatus, "DELETED"));
    }

    /** 某个一级评论下的回复分页（时间正序，最多两级）。 */
    default List<CommentEntity> selectReplies(UUID rootId, long offset, int limit) {
        return selectList(Wrappers.<CommentEntity>lambdaQuery()
                .eq(CommentEntity::getRootId, rootId)
                .ne(CommentEntity::getStatus, "DELETED")
                .orderByAsc(CommentEntity::getCreatedAt)
                .orderByAsc(CommentEntity::getId)
                .last("LIMIT " + limit + " OFFSET " + offset));
    }

    default long countReplies(UUID rootId) {
        return selectCount(Wrappers.<CommentEntity>lambdaQuery()
                .eq(CommentEntity::getRootId, rootId)
                .ne(CommentEntity::getStatus, "DELETED"));
    }

    /** 一批一级评论各自的回复数：一次 IN 查询组装，避免逐行查库。 */
    @Select(
            """
            <script>
            SELECT root_id, COUNT(*) AS reply_count
            FROM comments
            WHERE root_id IN
            <foreach item="id" collection="rootIds" open="(" separator="," close=")">#{id}</foreach>
              AND status &lt;&gt; 'DELETED'
            GROUP BY root_id
            </script>
            """)
    List<Map<String, Object>> selectReplyCounts(@Param("rootIds") Collection<UUID> rootIds);

    default Map<UUID, Long> replyCounts(Collection<UUID> rootIds) {
        if (rootIds.isEmpty()) {
            return Map.of();
        }
        Map<UUID, Long> counts = new HashMap<>();
        for (Map<String, Object> row : selectReplyCounts(rootIds)) {
            counts.put((UUID) row.get("root_id"), ((Number) row.get("reply_count")).longValue());
        }
        return counts;
    }

    default List<CommentEntity> rootsByIds(Collection<UUID> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        return selectList(Wrappers.<CommentEntity>lambdaQuery().in(CommentEntity::getId, ids));
    }

    default List<CommentEntity> repliesOfRootPreview(UUID rootId, int limit) {
        return selectReplies(rootId, 0, limit);
    }

    default java.util.Set<UUID> existingIds(Collection<UUID> ids) {
        if (ids.isEmpty()) {
            return java.util.Set.of();
        }
        return selectList(Wrappers.<CommentEntity>lambdaQuery().in(CommentEntity::getId, ids)).stream()
                .map(CommentEntity::getId)
                .collect(Collectors.toUnmodifiableSet());
    }

    /** 后台治理分页：包含已软删记录便于复审放行，可按作品过滤。 */
    default List<CommentEntity> selectAdminPage(UUID postId, long offset, int limit) {
        var wrapper = Wrappers.<CommentEntity>lambdaQuery()
                .orderByDesc(CommentEntity::getCreatedAt)
                .orderByDesc(CommentEntity::getId)
                .last("LIMIT " + limit + " OFFSET " + offset);
        if (postId != null) {
            wrapper.eq(CommentEntity::getPostId, postId);
        }
        return selectList(wrapper);
    }

    default long countAdmin(UUID postId) {
        var wrapper = Wrappers.<CommentEntity>lambdaQuery();
        if (postId != null) {
            wrapper.eq(CommentEntity::getPostId, postId);
        }
        return selectCount(wrapper);
    }
}
