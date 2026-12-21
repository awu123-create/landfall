package com.landfall.module.interaction.internal.comment;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** 单条评论视图：一级评论带回复数与回复预览，回复带被回复人昵称。 */
record CommentItemResp(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID commentId,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID postId,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID userId,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String nickname,
        String avatarUrl,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String content,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Instant createdAt,
        UUID rootId,
        String replyToNickname,
        Long replyCount,
        @Schema(description = "评论点赞数", requiredMode = Schema.RequiredMode.REQUIRED) long likeCount,
        @Schema(description = "当前访问者是否已点赞该评论；游客恒为 false", requiredMode = Schema.RequiredMode.REQUIRED) boolean liked,
        List<CommentItemResp> replies) {}
