package com.landfall.module.social.internal;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 关注/取关后的最新关系状态，调用方直接用返回值刷新按钮与粉丝数，无需二次查询。
 */
record FollowStateResp(
        @Schema(description = "当前访问者是否已关注目标用户", requiredMode = Schema.RequiredMode.REQUIRED) boolean following,
        @Schema(description = "双方是否构成互相关注", requiredMode = Schema.RequiredMode.REQUIRED) boolean mutualFollow,
        @Schema(description = "目标用户的粉丝数", requiredMode = Schema.RequiredMode.REQUIRED) long followerCount) {}
