package com.landfall.module.post.internal.authoring;

import com.landfall.module.post.PostVisibility;
import com.landfall.module.post.internal.query.PostMediaResp;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.UUID;

record PostEditResp(
        @Schema(description = "作品 ID", requiredMode = Schema.RequiredMode.REQUIRED) UUID postId,
        @Schema(description = "作品标题", requiredMode = Schema.RequiredMode.REQUIRED) String title,
        @Schema(description = "作品正文", requiredMode = Schema.RequiredMode.REQUIRED) String content,
        @Schema(description = "可见性", requiredMode = Schema.RequiredMode.REQUIRED) PostVisibility visibility,
        @Schema(description = "标签名列表", requiredMode = Schema.RequiredMode.REQUIRED) List<String> tagNames,
        @Schema(description = "已绑定素材 ID 列表（按展示顺序）", requiredMode = Schema.RequiredMode.REQUIRED) List<UUID> assetIds,
        @Schema(description = "已绑定素材明细（与 assetIds 同序，供编辑页回显缩略图）", requiredMode = Schema.RequiredMode.REQUIRED)
                List<PostMediaResp> media) {}
