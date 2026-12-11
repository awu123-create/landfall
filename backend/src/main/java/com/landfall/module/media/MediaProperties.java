package com.landfall.module.media;

import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * 媒体域的业务阈值：缩略图长边、单篇图片上限、视频时长上限，以及孤儿素材清理参数。
 *
 * <p>前三个阈值通过 {@code GET /api/v1/public/config/media} 下发前端做选文件前预检，避免客户端硬编码；
 * 清理参数只服务服务端定时任务，不下发前端。缺省值经 {@code @DefaultValue} 绑定生效，
 * 显式传入非正值会在 {@code @Validated} 下启动失败，不做静默回退。
 */
@Validated
@ConfigurationProperties(prefix = "landfall.media")
public record MediaProperties(
        @DefaultValue("640") @Positive int thumbnailMaxEdge,
        @DefaultValue("9") @Positive int maxImagesPerPost,
        @DefaultValue("60") @Positive int maxVideoDurationSeconds,
        @DefaultValue("24") @Positive int orphanRetentionHours,
        @DefaultValue("200") @Positive int cleanupBatchSize) {}
