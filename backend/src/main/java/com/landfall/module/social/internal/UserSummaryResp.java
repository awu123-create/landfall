package com.landfall.module.social.internal;

import java.util.UUID;

/**
 * 关注/粉丝列表行：用户展示信息 + 当前访问者对该用户的关注状态。
 */
record UserSummaryResp(
        UUID userId, String nickname, String avatarUrl, String bio, boolean following, boolean mutualFollow) {}
