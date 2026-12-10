package com.landfall.module.media;

import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 媒体域的业务阈值：缩略图长边、单篇图片上限与视频时长上限。
 *
 * <p>阈值通过 {@code GET /api/v1/public/config/media} 下发前端做选文件前预检，避免客户端硬编码。
 */
@Validated
@ConfigurationProperties(prefix = "landfall.media")
public record MediaProperties(
        @Positive int thumbnailMaxEdge, @Positive int maxImagesPerPost, @Positive int maxVideoDurationSeconds) {

    public MediaProperties {
        thumbnailMaxEdge = thumbnailMaxEdge <= 0 ? 640 : thumbnailMaxEdge;
        maxImagesPerPost = maxImagesPerPost <= 0 ? 9 : maxImagesPerPost;
        maxVideoDurationSeconds = maxVideoDurationSeconds <= 0 ? 60 : maxVideoDurationSeconds;
    }
}
