package com.landfall.module.post.internal.authoring;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;

record PostResp(@Schema(description = "新作品 ID", requiredMode = Schema.RequiredMode.REQUIRED) UUID postId) {}
