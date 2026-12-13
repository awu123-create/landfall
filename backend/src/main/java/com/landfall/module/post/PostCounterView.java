package com.landfall.module.post;

import java.math.BigDecimal;
import java.util.UUID;

/** 作品互动与评分汇总只读快照（供 {@code module.interaction} 读取，避免跨模块直查 {@code posts} 表）。 */
public record PostCounterView(
        UUID postId, int likeCount, int collectCount, int commentCount, int ratingCount, BigDecimal ratingAvg) {}
