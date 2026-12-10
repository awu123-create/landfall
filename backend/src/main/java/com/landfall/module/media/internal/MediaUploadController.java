package com.landfall.module.media.internal;

import com.landfall.common.api.ApiResponse;
import com.landfall.common.api.ErrorCode;
import com.landfall.common.openapi.OpenApiConfig;
import com.landfall.module.auth.AuthContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartFile;

@Tag(name = "media", description = "媒体上传与读取")
@RestController
@RequestMapping("/api/v1/media")
class MediaUploadController {

    private final MediaUploadService mediaUploadService;
    private final AuthContext authContext;

    MediaUploadController(MediaUploadService mediaUploadService, AuthContext authContext) {
        this.mediaUploadService = mediaUploadService;
        this.authContext = authContext;
    }

    @Operation(summary = "上传图片或视频素材（先传后绑，返回 UNBOUND 素材 ID）")
    @SecurityRequirement(name = OpenApiConfig.BEARER_SCHEME_NAME)
    @PostMapping(value = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    ApiResponse<MediaUploadResp> upload(@RequestPart("file") MultipartFile file) {
        return ApiResponse.ok(mediaUploadService.upload(authContext.requireUserId(), file));
    }

    // 超过传输层 multipart 硬上限时仍回业务错误码，避免前端收到无语义的 500
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    ResponseEntity<ApiResponse<Void>> handleMaxUploadSize() {
        ErrorCode errorCode = ErrorCode.FILE_TOO_LARGE;
        return ResponseEntity.status(errorCode.httpStatus()).body(ApiResponse.error(errorCode));
    }
}
