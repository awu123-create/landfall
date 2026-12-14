package com.landfall.common.activity;

import java.util.Objects;
import java.util.UUID;

/**
 * 指定统计时间窗口内单个用户的累计活跃行为次数投影，供后台统计看板聚合活跃用户排行。
 */
public record UserActivityCount(UUID userId, long actionCount) {

    public UserActivityCount {
        Objects.requireNonNull(userId, "userId must not be null");
        if (actionCount <= 0) {
            throw new IllegalArgumentException("actionCount must be positive");
        }
    }
}
