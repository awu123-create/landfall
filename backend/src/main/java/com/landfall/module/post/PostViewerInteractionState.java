package com.landfall.module.post;

/** 当前登录访问者在单篇作品上的赞、藏与个人打分快照。 */
public record PostViewerInteractionState(boolean liked, boolean collected, Integer myRating) {}
