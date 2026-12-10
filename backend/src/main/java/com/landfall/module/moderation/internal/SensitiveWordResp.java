package com.landfall.module.moderation.internal;

import com.landfall.module.moderation.SensitiveWordLevel;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;

record SensitiveWordResp(
        @Schema(description = "敏感词主键 UUID", requiredMode = Schema.RequiredMode.REQUIRED) UUID wordId,
        @Schema(description = "归一化后的敏感词文本", requiredMode = Schema.RequiredMode.REQUIRED) String word,
        @Schema(description = "处置级别：HIGH / NORMAL", requiredMode = Schema.RequiredMode.REQUIRED)
                SensitiveWordLevel level,
        @Schema(description = "词条分类", requiredMode = Schema.RequiredMode.REQUIRED) String category,
        @Schema(description = "是否启用", requiredMode = Schema.RequiredMode.REQUIRED) boolean enabled,
        @Schema(description = "创建时间", requiredMode = Schema.RequiredMode.REQUIRED) Instant createdAt,
        @Schema(description = "更新时间", requiredMode = Schema.RequiredMode.REQUIRED) Instant updatedAt) {

    static SensitiveWordResp from(SensitiveWordEntity entity) {
        return new SensitiveWordResp(
                entity.getId(),
                entity.getWord(),
                entity.getLevel(),
                entity.getCategory(),
                Boolean.TRUE.equals(entity.getEnabled()),
                entity.getCreatedAt(),
                entity.getUpdatedAt());
    }
}
