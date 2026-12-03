package com.landfall.module.media.internal;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.UUID;
import org.springframework.core.io.Resource;
import org.springframework.http.MediaType;
import org.springframework.http.MediaTypeFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "media", description = "媒体文件读取")
@RestController
@RequestMapping("/api/v1/public/media")
class MediaFileController {

    private final MediaFileService mediaFileService;

    MediaFileController(MediaFileService mediaFileService) {
        this.mediaFileService = mediaFileService;
    }

    @Operation(summary = "读取图片原始字节流")
    @GetMapping("/{assetId}/raw")
    ResponseEntity<Resource> serveImage(@PathVariable UUID assetId) {
        Resource resource = mediaFileService.loadImage(assetId);
        MediaType mediaType = MediaTypeFactory.getMediaType(resource).orElse(MediaType.APPLICATION_OCTET_STREAM);
        return ResponseEntity.ok().contentType(mediaType).body(resource);
    }
}
