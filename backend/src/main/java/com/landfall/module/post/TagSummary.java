package com.landfall.module.post;

import java.time.Instant;
import java.util.UUID;

/**
 * 管理后台标签列表行：{@code postCount} 为该标签当前关联的作品数。
 */
public record TagSummary(UUID tagId, String name, long postCount, Instant createdAt) {}
