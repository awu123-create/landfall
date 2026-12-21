package com.landfall.module.post.internal.authoring;

import com.landfall.module.post.PostVisibility;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;

record CreatePostReq(
        @Schema(description = "作品标题", requiredMode = Schema.RequiredMode.REQUIRED)
                @NotBlank(message = "标题不能为空") @Size(max = 100, message = "标题长度不能超过 100 位") String title,
        @Schema(description = "作品正文", requiredMode = Schema.RequiredMode.REQUIRED) @NotBlank(message = "正文不能为空") String content,
        @Schema(description = "可见性，缺省 PUBLIC") PostVisibility visibility,
        @Schema(description = "标签列表，例如 [\"Java\", \"后端\"]") List<String> tagNames,
        @Schema(description = "已上传素材 ID 列表，顺序即展示顺序；为空表示纯文本作品") List<UUID> assetIds) {}
