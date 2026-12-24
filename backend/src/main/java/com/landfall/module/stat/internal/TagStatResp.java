package com.landfall.module.stat.internal;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.Objects;
import java.util.UUID;

/**
 * 热门标签统计项：标签标识、名称与已发布公开关联作品数（仅 PUBLISHED + PUBLIC，排除 PRIVATE、FRIENDS、TAKEDOWN、DELETED）。
 */
record TagStatResp(
        @Schema(description = "标签 ID", requiredMode = Schema.RequiredMode.REQUIRED) UUID tagId,
        @Schema(description = "归一化标签名称", requiredMode = Schema.RequiredMode.REQUIRED) String name,
        @Schema(
                        description = "关联的已发布公开作品数量（仅 PUBLISHED + PUBLIC，排除 PRIVATE、FRIENDS、TAKEDOWN、DELETED）",
                        requiredMode = Schema.RequiredMode.REQUIRED)
                long postCount) {

    TagStatResp {
        Objects.requireNonNull(tagId, "tagId must not be null");
        Objects.requireNonNull(name, "name must not be null");
    }
}
