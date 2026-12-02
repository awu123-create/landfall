package com.landfall.module.social.internal;

import java.util.UUID;

/**
 * 公开个人主页聚合视图：关注数/粉丝数来自 {@code user_follows} 实时统计，
 * {@code following} / {@code mutualFollow} / {@code self} 均相对当前访问者（游客三者均为 {@code false}）。
 */
record UserProfileResp(
        UUID userId,
        String nickname,
        String avatarUrl,
        String bio,
        long followerCount,
        long followingCount,
        boolean following,
        boolean mutualFollow,
        boolean self) {}
