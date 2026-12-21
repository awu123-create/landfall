package com.landfall.module.media.internal.cleanup;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 定时触发孤儿素材清理；调度开关与 cron 见 {@link MediaCleanupConfig} 与 {@code landfall.media.cleanup-*}。 */
@Component
class MediaOrphanCleanupJob {

    private static final Logger log = LoggerFactory.getLogger(MediaOrphanCleanupJob.class);

    private final MediaOrphanCleanupService mediaOrphanCleanupService;

    MediaOrphanCleanupJob(MediaOrphanCleanupService mediaOrphanCleanupService) {
        this.mediaOrphanCleanupService = mediaOrphanCleanupService;
    }

    @Scheduled(cron = "${landfall.media.cleanup-cron:0 17 * * * *}")
    void run() {
        try {
            int deleted = mediaOrphanCleanupService.cleanupExpiredOrphans();
            if (deleted > 0) {
                log.info("已清理 {} 条超期未绑定媒体素材", deleted);
            }
        } catch (RuntimeException ex) {
            // 定时任务不能把异常抛给调度线程，否则后续触发会被静默取消
            log.error("媒体孤儿素材清理失败", ex);
        }
    }
}
