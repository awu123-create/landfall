package com.landfall.module.post.internal.query;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 当前访问者在作品详情上的互动与关注状态。
 *
 * <p>游客时整个对象为 {@code null}；已登录时 {@code liked}/{@code collected} 来自真实互动记录，
 * {@code myRating} 为本人评分（未评分为 {@code null}），{@code followingAuthor} 与 {@code mutualFollow}
 * 分别表示「是否关注了作者」与「作者是否也关注了访问者」两个方向。
 */
@Schema(description = "当前访问者的互动与关注状态（游客为 null）")
public record PostViewerStateResp(
        Boolean liked, Boolean collected, Boolean followingAuthor, Boolean mutualFollow, Integer myRating) {}
