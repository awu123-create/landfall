package com.landfall.module.media.internal;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.UUID;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "media", description = "媒体上传、读取与播放")
@RestController
@RequestMapping("/api/v1/public/media")
class MediaStreamController {

    private final MediaStreamService mediaStreamService;

    MediaStreamController(MediaStreamService mediaStreamService) {
        this.mediaStreamService = mediaStreamService;
    }

    @Operation(summary = "读取原始字节流（图片/视频，支持 HTTP Range 206）")
    @GetMapping("/{assetId}/raw")
    ResponseEntity<Resource> raw(
            @PathVariable UUID assetId,
            @RequestHeader(value = HttpHeaders.RANGE, required = false) String rangeHeader) {
        return mediaStreamService.openRaw(assetId, rangeHeader);
    }

    @Operation(summary = "读取图片缩略图")
    @GetMapping("/{assetId}/thumb")
    ResponseEntity<Resource> thumb(@PathVariable UUID assetId) {
        return mediaStreamService.openThumb(assetId);
    }

    @Operation(summary = "读取视频封面（未抽帧时 404）")
    @GetMapping("/{assetId}/cover")
    ResponseEntity<Resource> cover(@PathVariable UUID assetId) {
        return mediaStreamService.openCover(assetId);
    }
}
