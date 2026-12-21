package com.landfall.module.media.internal;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.util.unit.DataSize;
import org.springframework.validation.annotation.Validated;

/**
 * 媒体域运维配置：单文件大小上限与孤儿素材清理参数。
 *
 * <p>允许的扩展名、单篇图片上限与视频时长上限是绑定代码实现的固定产品规则，已收口为模块内常量；
 * 仅随部署环境变化或运维需不发版调整的参数留在本配置中。缺省值写在 {@code application.yml}，
 * 这里保留 {@code @DefaultValue} 仅用于无 YAML 的切片单测对齐；显式非法值在启动期直接失败。
 */
@Validated
@ConfigurationProperties(prefix = "landfall.media")
public record MediaProperties(
        @DefaultValue("50MB") @NotNull DataSize maxFileSize,
        @DefaultValue("24") @Positive int orphanRetentionHours,
        @DefaultValue("200") @Positive int cleanupBatchSize,
        @DefaultValue("true") boolean cleanupEnabled,
        @DefaultValue("0 17 * * * *") @NotBlank String cleanupCron) {

    @AssertTrue(message = "landfall.media.max-file-size must be greater than 0") public boolean isMaxFileSizePositive() {
        return maxFileSize != null && maxFileSize.toBytes() > 0;
    }

    @AssertTrue(message = "landfall.media.cleanup-cron must be a valid cron expression") public boolean isCleanupCronValid() {
        return cleanupCron != null && !cleanupCron.isBlank() && CronExpression.isValidExpression(cleanupCron);
    }
}
