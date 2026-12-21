package com.landfall.module.media.internal.cleanup;

import com.landfall.module.media.internal.MediaProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.SchedulingConfigurer;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;

/**
 * 按强类型运维配置显式注册孤儿素材清理调度，不再通过配置占位符散读 cron。
 *
 * <p>集成测试用 {@code landfall.media.cleanup-enabled=false} 关掉调度、直接调用服务方法，
 * 避免定时任务在断言窗口内把测试数据清掉，保证结果确定。
 */
@Configuration
@EnableScheduling
class MediaCleanupConfig implements SchedulingConfigurer {

    private final MediaProperties mediaProperties;
    private final MediaOrphanCleanupJob mediaOrphanCleanupJob;

    MediaCleanupConfig(MediaProperties mediaProperties, MediaOrphanCleanupJob mediaOrphanCleanupJob) {
        this.mediaProperties = mediaProperties;
        this.mediaOrphanCleanupJob = mediaOrphanCleanupJob;
    }

    @Override
    public void configureTasks(ScheduledTaskRegistrar taskRegistrar) {
        if (mediaProperties.cleanupEnabled()) {
            taskRegistrar.addCronTask(mediaOrphanCleanupJob::run, mediaProperties.cleanupCron());
        }
    }
}
