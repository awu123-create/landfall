package com.landfall.module.post.internal.query;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;

@Schema(description = "作品作者摘要")
public record PostAuthorResp(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID userId,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String nickname,
        String avatarUrl) {}
