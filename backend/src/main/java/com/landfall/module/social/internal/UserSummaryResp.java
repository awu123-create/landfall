package com.landfall.module.social.internal;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;

/**
 * 关注/粉丝列表行：用户展示信息 + 当前访问者对该用户的关注状态。
 */
record UserSummaryResp(
        @Schema(description = "用户主键 UUID", requiredMode = Schema.RequiredMode.REQUIRED) UUID userId,
        @Schema(description = "昵称", requiredMode = Schema.RequiredMode.REQUIRED) String nickname,
        @Schema(description = "头像地址") String avatarUrl,
        @Schema(description = "个人简介", requiredMode = Schema.RequiredMode.REQUIRED) String bio,
        @Schema(description = "当前访问者是否已关注该用户", requiredMode = Schema.RequiredMode.REQUIRED) boolean following,
        @Schema(description = "是否与当前访问者互相关注", requiredMode = Schema.RequiredMode.REQUIRED) boolean mutualFollow) {}
