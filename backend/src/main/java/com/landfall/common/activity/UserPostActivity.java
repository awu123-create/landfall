package com.landfall.common.activity;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * 用户针对具体作品产生的活跃互动行为记录投影，供推荐排序模块计算用户标签偏好。
 */
public record UserPostActivity(UUID postId, ActivityAction actionType, Instant createdAt) {

    public UserPostActivity {
        Objects.requireNonNull(postId, "postId must not be null");
        Objects.requireNonNull(actionType, "actionType must not be null");
        Objects.requireNonNull(createdAt, "createdAt must not be null");
    }
}
