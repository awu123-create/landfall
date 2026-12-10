package com.landfall.module.post.internal;

import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;

/**
 * 发现流排序档位。契约见 {@code docs/standards/api-contract.md} 的「作品读接口」。
 *
 * <p>{@link #RECOMMEND} 由包 7 的 {@code PostRecommendationRanker} 融合互动热度、时间衰减与用户近期标签偏好计算；
 * 游客、冷启动用户自动退化为纯互动热度 + 时间衰减，超出候选池深分页时退化为 {@link #LATEST}。
 */
public enum PostSort {
    LATEST("p.created_at DESC, p.id DESC"),
    HOT("(p.like_count * 3 + p.collect_count * 4 + p.comment_count * 2) DESC, p.created_at DESC, p.id DESC"),
    TOP_RATED("p.rating_avg DESC, p.rating_count DESC, p.created_at DESC, p.id DESC"),
    RECOMMEND("p.created_at DESC, p.id DESC");

    private final String orderBy;

    PostSort(String orderBy) {
        this.orderBy = orderBy;
    }

    /** 只能拼接代码内常量，不接受外部传入的原始 SQL。 */
    String orderByClause() {
        return orderBy;
    }

    static PostSort parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return LATEST;
        }
        try {
            return PostSort.valueOf(raw.strip().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "不支持的排序档位：" + raw);
        }
    }
}
