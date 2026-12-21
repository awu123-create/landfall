package com.landfall.module.media.internal.upload;

import com.landfall.common.api.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "media", description = "媒体对象存储预签名直传与配置")
@RestController
@RequestMapping("/api/v1/public/config")
class MediaUploadConfigController {

    private final MediaUploadService mediaUploadService;

    MediaUploadConfigController(MediaUploadService mediaUploadService) {
        this.mediaUploadService = mediaUploadService;
    }

    @Operation(summary = "读取媒体上传限制（游客可读，供前端选文件前预检）")
    @GetMapping("/media")
    ApiResponse<MediaUploadConfigResp> uploadConfig() {
        return ApiResponse.ok(mediaUploadService.uploadConfig());
    }
}
