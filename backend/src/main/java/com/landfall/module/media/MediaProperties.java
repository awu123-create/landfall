package com.landfall.module.media;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.unit.DataSize;
import org.springframework.validation.annotation.Validated;

/**
 * 媒体域配置：上传准入（单文件大小上限与允许扩展名）、单篇图片上限、视频时长上限，以及孤儿素材清理参数。
 *
 * <p>上传准入、单篇图片上限与视频时长上限通过 {@code GET /api/v1/public/config/media} 下发前端做选文件前预检，
 * 避免客户端硬编码；清理参数只服务服务端定时任务，不下发前端。缺省值经 {@code @DefaultValue} 绑定生效，
 * 整数阈值与扩展名清单由 {@code @Validated} 在启动期校验。
 */
@Validated
@ConfigurationProperties(prefix = "landfall.media")
public record MediaProperties(
        @DefaultValue("9") @Positive int maxImagesPerPost,
        @DefaultValue("60") @Positive int maxVideoDurationSeconds,
        @DefaultValue("24") @Positive int orphanRetentionHours,
        @DefaultValue("200") @Positive int cleanupBatchSize,
        @DefaultValue("50MB") @NotNull DataSize maxFileSize,
        @DefaultValue({"jpg", "jpeg", "png", "mp4"}) @NotEmpty List<String> allowedExtensions) {}
