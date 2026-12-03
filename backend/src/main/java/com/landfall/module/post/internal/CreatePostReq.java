package com.landfall.module.post.internal;

import com.landfall.module.post.PostVisibility;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;

record CreatePostReq(
        @Schema(description = "作品标题", requiredMode = Schema.RequiredMode.REQUIRED)
                @NotBlank(message = "标题不能为空") @Size(max = 100, message = "标题长度不能超过 100 位") String title,
        @Schema(description = "纯文本正文", requiredMode = Schema.RequiredMode.REQUIRED) @NotBlank(message = "正文不能为空") String content,
        @Schema(description = "可见性，缺省 PUBLIC") PostVisibility visibility,
        @Schema(description = "标签列表，例如 [\"Java\", \"后端\"]") List<String> tagNames) {}
