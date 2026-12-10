package com.landfall.module.media;

import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 媒体域的业务阈值：缩略图长边、单篇图片上限、视频时长上限，以及孤儿素材清理参数。
 *
 * <p>前三个阈值通过 {@code GET /api/v1/public/config/media} 下发前端做选文件前预检，避免客户端硬编码；
 * 清理参数只服务服务端定时任务，不下发前端。
 */
@Validated
@ConfigurationProperties(prefix = "landfall.media")
public record MediaProperties(
        @Positive int thumbnailMaxEdge,
        @Positive int maxImagesPerPost,
        @Positive int maxVideoDurationSeconds,
        @Positive int orphanRetentionHours,
        @Positive int cleanupBatchSize) {

    public MediaProperties {
        thumbnailMaxEdge = thumbnailMaxEdge <= 0 ? 640 : thumbnailMaxEdge;
        maxImagesPerPost = maxImagesPerPost <= 0 ? 9 : maxImagesPerPost;
        maxVideoDurationSeconds = maxVideoDurationSeconds <= 0 ? 60 : maxVideoDurationSeconds;
        orphanRetentionHours = orphanRetentionHours <= 0 ? 24 : orphanRetentionHours;
        cleanupBatchSize = cleanupBatchSize <= 0 ? 200 : cleanupBatchSize;
    }
}
