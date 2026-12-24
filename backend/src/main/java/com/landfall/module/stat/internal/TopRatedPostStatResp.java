package com.landfall.module.stat.internal;

import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.util.Objects;
import java.util.UUID;

/**
 * 高分作品排行项：按评分均分、评分数、点赞数倒序排列的已发布公开且有评分作品
 * （仅 PUBLISHED + PUBLIC，排除 PRIVATE、FRIENDS、TAKEDOWN、DELETED）。
 */
record TopRatedPostStatResp(
        @Schema(description = "作品 ID", requiredMode = Schema.RequiredMode.REQUIRED) UUID postId,
        @Schema(description = "作品标题", requiredMode = Schema.RequiredMode.REQUIRED) String title,
        @Schema(description = "作者昵称", requiredMode = Schema.RequiredMode.REQUIRED) String authorNickname,
        @Schema(description = "内容形态（TEXT / IMAGE / VIDEO）", requiredMode = Schema.RequiredMode.REQUIRED)
                String contentType,
        @Schema(description = "平均评分（0.00 - 5.00）", requiredMode = Schema.RequiredMode.REQUIRED) BigDecimal ratingAvg,
        @Schema(description = "参与评分人数", requiredMode = Schema.RequiredMode.REQUIRED) int ratingCount,
        @Schema(description = "累计点赞数", requiredMode = Schema.RequiredMode.REQUIRED) int likeCount) {

    TopRatedPostStatResp {
        Objects.requireNonNull(postId, "postId must not be null");
        Objects.requireNonNull(title, "title must not be null");
        Objects.requireNonNull(authorNickname, "authorNickname must not be null");
        Objects.requireNonNull(contentType, "contentType must not be null");
        Objects.requireNonNull(ratingAvg, "ratingAvg must not be null");
    }
}
