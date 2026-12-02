package com.landfall.module.social.internal;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;

/**
 * 公开个人主页聚合视图：关注数/粉丝数来自 {@code user_follows} 实时统计，
 * {@code following} / {@code mutualFollow} / {@code self} 均相对当前访问者（游客三者均为 {@code false}）。
 */
record UserProfileResp(
        @Schema(description = "用户主键 UUID", requiredMode = Schema.RequiredMode.REQUIRED) UUID userId,
        @Schema(description = "昵称", requiredMode = Schema.RequiredMode.REQUIRED) String nickname,
        @Schema(description = "头像地址") String avatarUrl,
        @Schema(description = "个人简介", requiredMode = Schema.RequiredMode.REQUIRED) String bio,
        @Schema(description = "粉丝数", requiredMode = Schema.RequiredMode.REQUIRED) long followerCount,
        @Schema(description = "关注数", requiredMode = Schema.RequiredMode.REQUIRED) long followingCount,
        @Schema(description = "当前访问者是否已关注该用户", requiredMode = Schema.RequiredMode.REQUIRED) boolean following,
        @Schema(description = "是否与当前访问者互相关注", requiredMode = Schema.RequiredMode.REQUIRED) boolean mutualFollow,
        @Schema(description = "是否访问的是自己的主页", requiredMode = Schema.RequiredMode.REQUIRED) boolean self) {}
