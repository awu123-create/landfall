package com.landfall.module.interaction.internal.comment;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.UUID;

/** 发表评论/回复请求：一级评论不传 parentId；回复传 parentId（回复对象据此推导）。 */
record CreateCommentReq(
        @Schema(description = "被回复评论 id；一级评论不传") UUID parentId,
        @NotBlank @Size(max = 500) @Schema(description = "评论正文", requiredMode = Schema.RequiredMode.REQUIRED)
                String content) {}
