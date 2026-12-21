package com.landfall.module.media.internal.upload;

import com.landfall.common.api.ApiResponse;
import com.landfall.common.openapi.OpenApiConfig;
import com.landfall.module.auth.AuthContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "media", description = "媒体对象存储预签名直传与配置")
@RestController
@RequestMapping("/api/v1/media")
class MediaUploadController {

    private final MediaUploadService mediaUploadService;
    private final AuthContext authContext;

    MediaUploadController(MediaUploadService mediaUploadService, AuthContext authContext) {
        this.mediaUploadService = mediaUploadService;
        this.authContext = authContext;
    }

    @Operation(summary = "申请媒体对象存储预签名直传授权（先传后绑第一步）")
    @SecurityRequirement(name = OpenApiConfig.BEARER_SCHEME_NAME)
    @PostMapping("/uploads")
    ApiResponse<CreateMediaUploadResp> createMediaUpload(@Valid @RequestBody CreateMediaUploadReq req) {
        return ApiResponse.ok(mediaUploadService.createUpload(authContext.requireUserId(), req));
    }

    @Operation(summary = "确认媒体对象存储直传完成并核验头部魔数（先传后绑第二步）")
    @SecurityRequirement(name = OpenApiConfig.BEARER_SCHEME_NAME)
    @PostMapping("/uploads/{sessionId}/complete")
    ApiResponse<MediaUploadResp> completeMediaUpload(
            @PathVariable("sessionId") UUID sessionId, @Valid @RequestBody CompleteMediaUploadReq req) {
        return ApiResponse.ok(mediaUploadService.completeUpload(authContext.requireUserId(), sessionId, req));
    }
}
