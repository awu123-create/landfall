package com.landfall.module.interaction.internal;

import java.util.List;
import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 批量互动状态所需的互动计数快照。 */
@Mapper
interface PostInteractionCountMapper {

    @Select(
            """
            <script>
            SELECT id AS post_id, like_count, collect_count
            FROM posts
            WHERE id IN
            <foreach item="id" collection="postIds" open="(" separator="," close=")">#{id}</foreach>
            </script>
            """)
    List<PostInteractionCountRow> selectCounts(@Param("postIds") List<UUID> postIds);
}
