package com.landfall.module.interaction.internal.rating;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * 作品评分记录：{@code (post_id, user_id)} 唯一，同一用户重复打分只更新原记录。
 */
@TableName("post_ratings")
public class PostRatingEntity {

    @TableId
    private UUID id;

    private UUID postId;
    private UUID userId;
    private Integer score;
    private Instant createdAt;
    private Instant updatedAt;

    static PostRatingEntity of(UUID postId, UUID userId, int score) {
        PostRatingEntity rating = new PostRatingEntity();
        rating.postId = Objects.requireNonNull(postId, "postId must not be null");
        rating.userId = Objects.requireNonNull(userId, "userId must not be null");
        rating.score = score;
        return rating;
    }

    UUID getPostId() {
        return postId;
    }

    UUID getUserId() {
        return userId;
    }

    public Integer getScore() {
        return score;
    }

    void setScore(Integer score) {
        this.score = score;
    }
}
