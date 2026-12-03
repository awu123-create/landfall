package com.landfall.module.post.internal;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 当前访问者的互动状态。
 *
 * <p>本周切片只有作者信息可用：点赞/收藏依赖包 4 的表（#18），关注与互关依赖包 5 的公开门面（#56）。
 * 因此对象本身返回 {@code null} 而不是全 {@code false}——{@code false} 表示「确定没有」，
 * {@code null} 表示「尚不可知」，两者对 UI 的含义不同，不允许编造。
 */
@Schema(description = "当前访问者的互动状态（本周未接入，登录用户也为 null）")
public record PostViewerStateResp(
        Boolean liked, Boolean collected, Boolean followingAuthor, Boolean mutualFollow, Integer myRating) {}
