package com.landfall.module.interaction.internal.engagement;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * 作品收藏记录：{@code (post_id, user_id)} 唯一，重复收藏由唯一约束拦截并按幂等成功处理。
 */
@TableName("post_collects")
class PostCollectEntity {

    @TableId
    private UUID id;

    private UUID postId;
    private UUID userId;
    private Instant createdAt;

    static PostCollectEntity of(UUID postId, UUID userId) {
        PostCollectEntity collect = new PostCollectEntity();
        collect.postId = Objects.requireNonNull(postId, "postId must not be null");
        collect.userId = Objects.requireNonNull(userId, "userId must not be null");
        return collect;
    }

    UUID getPostId() {
        return postId;
    }

    UUID getUserId() {
        return userId;
    }
}
