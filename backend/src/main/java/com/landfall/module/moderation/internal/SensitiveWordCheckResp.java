package com.landfall.module.moderation.internal;

import com.landfall.module.moderation.SensitiveCheckResult;
import com.landfall.module.moderation.SensitiveWordLevel;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

record SensitiveWordCheckResp(
        @Schema(description = "是否命中敏感词", requiredMode = Schema.RequiredMode.REQUIRED) boolean hit,
        @Schema(description = "命中的最高处置级别，未命中时为 null") SensitiveWordLevel highestLevel,
        @Schema(description = "命中的词条明细", requiredMode = Schema.RequiredMode.REQUIRED)
                List<SensitiveWordHitResp> matches) {

    static SensitiveWordCheckResp from(SensitiveCheckResult result) {
        List<SensitiveWordHitResp> items = result.matches().stream()
                .map(match -> new SensitiveWordHitResp(match.word(), match.level()))
                .toList();
        return new SensitiveWordCheckResp(result.hit(), result.highestLevel(), items);
    }

    record SensitiveWordHitResp(
            @Schema(description = "命中的敏感词", requiredMode = Schema.RequiredMode.REQUIRED) String word,
            @Schema(description = "词条级别", requiredMode = Schema.RequiredMode.REQUIRED) SensitiveWordLevel level) {}
}
