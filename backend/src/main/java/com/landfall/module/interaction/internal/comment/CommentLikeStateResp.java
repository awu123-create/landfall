package com.landfall.module.interaction.internal.comment;

import io.swagger.v3.oas.annotations.media.Schema;

/** 评论点赞状态：返回最新点赞数与当前访问者是否已赞。 */
record CommentLikeStateResp(
        @Schema(description = "评论点赞总数", requiredMode = Schema.RequiredMode.REQUIRED) long likeCount,
        @Schema(description = "当前访问者是否已点赞该评论", requiredMode = Schema.RequiredMode.REQUIRED) boolean liked) {}
