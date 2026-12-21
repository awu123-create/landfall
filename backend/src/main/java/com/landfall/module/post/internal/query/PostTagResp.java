package com.landfall.module.post.internal.query;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;

@Schema(description = "作品标签")
public record PostTagResp(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID tagId,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String name) {}
