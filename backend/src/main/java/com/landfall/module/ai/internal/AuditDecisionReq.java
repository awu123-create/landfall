package com.landfall.module.ai.internal;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Size;

@Schema(description = "人工复审裁决请求")
record AuditDecisionReq(
        @Schema(description = "复审说明（可选，最多 500 字）") @Size(max = 500, message = "复审说明不能超过 500 字") String reason) {}
