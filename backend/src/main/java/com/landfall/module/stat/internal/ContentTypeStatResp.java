package com.landfall.module.stat.internal;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.Objects;

/**
 * 内容类型占比分布项：固定返回 TEXT / IMAGE / VIDEO 三种形态（无作品时补 0）。
 */
record ContentTypeStatResp(
        @Schema(description = "内容形态（TEXT / IMAGE / VIDEO）", requiredMode = Schema.RequiredMode.REQUIRED)
                String contentType,
        @Schema(description = "该形态已发布作品数量", requiredMode = Schema.RequiredMode.REQUIRED) long count) {

    ContentTypeStatResp {
        Objects.requireNonNull(contentType, "contentType must not be null");
    }
}
