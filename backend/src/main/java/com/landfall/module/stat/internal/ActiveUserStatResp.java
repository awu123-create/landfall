package com.landfall.module.stat.internal;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.Objects;
import java.util.UUID;

/**
 * 近 7 日活跃用户排行项：按活跃行为总次数倒序、用户 ID 升序排列，且仅含查询时未软删的有效用户。
 */
record ActiveUserStatResp(
        @Schema(description = "用户 ID", requiredMode = Schema.RequiredMode.REQUIRED) UUID userId,
        @Schema(description = "用户昵称", requiredMode = Schema.RequiredMode.REQUIRED) String nickname,
        @Schema(description = "近 7 日累计活跃行为次数（排除已软删账号）", requiredMode = Schema.RequiredMode.REQUIRED) long actionCount) {

    ActiveUserStatResp {
        Objects.requireNonNull(userId, "userId must not be null");
        Objects.requireNonNull(nickname, "nickname must not be null");
    }
}
