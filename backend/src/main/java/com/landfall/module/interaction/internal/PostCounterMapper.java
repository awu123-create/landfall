package com.landfall.module.interaction.internal;

import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

/**
 * 作品互动计数冗余列维护。
 *
 * <p>{@code posts} 表归属包 2，按 {@code docs/standards/java/code.md} 跨模块禁区，包 4 不得 import
 * 其 {@code internal} 类；这里只对两个互动计数列做同事务原子增减（不做「读旧值再整行覆盖」），
 * 与包 3 详情的 {@code post.stats.likeCount} 保持同一口径。后续包 2 提供计数门面后替换本 Mapper。
 */
@Mapper
interface PostCounterMapper {

    @Update("UPDATE posts SET like_count = GREATEST(like_count + #{delta}, 0) WHERE id = #{postId}")
    int addLikeCount(@Param("postId") UUID postId, @Param("delta") int delta);

    @Update("UPDATE posts SET collect_count = GREATEST(collect_count + #{delta}, 0) WHERE id = #{postId}")
    int addCollectCount(@Param("postId") UUID postId, @Param("delta") int delta);
}
