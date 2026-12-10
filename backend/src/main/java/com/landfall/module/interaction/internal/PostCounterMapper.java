package com.landfall.module.interaction.internal;

import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/**
 * 作品侧字段维护：点赞/收藏/评论计数与评分聚合，以及存在性/作者查询。
 *
 * <p>{@code posts} 表归属包 2，按 {@code docs/standards/java/code.md} 跨模块禁区，包 4 不 import 其
 * {@code internal} 类；这里只做单列原子增减与聚合刷新，不做整行覆盖。
 */
@Mapper
interface PostCounterMapper {

    @Update("UPDATE posts SET like_count = GREATEST(like_count + #{delta}, 0) WHERE id = #{postId}")
    int addLikeCount(@Param("postId") UUID postId, @Param("delta") int delta);

    @Update("UPDATE posts SET collect_count = GREATEST(collect_count + #{delta}, 0) WHERE id = #{postId}")
    int addCollectCount(@Param("postId") UUID postId, @Param("delta") int delta);

    @Update("UPDATE posts SET comment_count = GREATEST(comment_count + #{delta}, 0) WHERE id = #{postId}")
    int addCommentCount(@Param("postId") UUID postId, @Param("delta") int delta);

    /** 可互动的作品作者；作品不存在或已删除/下架时返回 null。 */
    @Select("SELECT author_id FROM posts WHERE id = #{postId} AND status = 'PUBLISHED'")
    UUID selectInteractableAuthorId(@Param("postId") UUID postId);

    @Select("SELECT COALESCE(rating_avg, 0) FROM posts WHERE id = #{postId}")
    Double selectRatingAvg(@Param("postId") UUID postId);

    @Select("SELECT rating_count FROM posts WHERE id = #{postId}")
    Long selectRatingCount(@Param("postId") UUID postId);

    /** 按明细重算均分/人数，避免「读旧值 +1 再写回」的并发丢数。 */
    @Update(
            """
            UPDATE posts p
            SET rating_sum = s.sum_score,
                rating_count = s.cnt,
                rating_avg = COALESCE(ROUND(s.sum_score::numeric / NULLIF(s.cnt, 0), 2), 0)
            FROM (
                SELECT COALESCE(SUM(score), 0) AS sum_score, COUNT(*) AS cnt
                FROM post_ratings
                WHERE post_id = #{postId}
            ) s
            WHERE p.id = #{postId}
            """)
    int refreshRatingAggregates(@Param("postId") UUID postId);
}
