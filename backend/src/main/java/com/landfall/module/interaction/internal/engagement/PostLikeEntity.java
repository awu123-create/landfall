package com.landfall.module.interaction.internal.engagement;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * 作品点赞记录：{@code (post_id, user_id)} 唯一，重复点赞由唯一约束拦截并按幂等成功处理。
 */
@TableName("post_likes")
class PostLikeEntity {

    @TableId
    private UUID id;

    private UUID postId;
    private UUID userId;
    private Instant createdAt;

    static PostLikeEntity of(UUID postId, UUID userId) {
        PostLikeEntity like = new PostLikeEntity();
        like.postId = Objects.requireNonNull(postId, "postId must not be null");
        like.userId = Objects.requireNonNull(userId, "userId must not be null");
        return like;
    }

    UUID getPostId() {
        return postId;
    }

    UUID getUserId() {
        return userId;
    }
}
