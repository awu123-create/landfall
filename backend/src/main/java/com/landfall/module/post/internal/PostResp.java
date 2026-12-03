package com.landfall.module.post.internal;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;

record PostResp(
        @Schema(description = "新作品 ID", requiredMode = Schema.RequiredMode.REQUIRED) 
        UUID postId,
        
        @Schema(description = "作品类型", requiredMode = Schema.RequiredMode.REQUIRED) 
        String contentType // 注意这里：为了对齐契约，我们在 Java 里就叫 contentType
) {}