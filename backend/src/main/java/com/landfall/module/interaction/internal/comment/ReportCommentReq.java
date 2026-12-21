package com.landfall.module.interaction.internal.comment;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** 举报评论请求：原因必填，最长 200 字。 */
record ReportCommentReq(
        @NotBlank @Size(max = 200) @Schema(description = "举报原因，最长 200 字", requiredMode = Schema.RequiredMode.REQUIRED)
                String reason) {}
