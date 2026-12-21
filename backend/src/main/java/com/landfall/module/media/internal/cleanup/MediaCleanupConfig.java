package com.landfall.module.media.internal.cleanup;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 仅在显式开启清理时注册调度能力。
 *
 * <p>集成测试用 {@code landfall.media.cleanup-enabled=false} 关掉调度、直接调用服务方法，
 * 避免定时任务在断言窗口内把测试数据清掉，保证结果确定。
 */
@Configuration
@EnableScheduling
@ConditionalOnProperty(prefix = "landfall.media", name = "cleanup-enabled", havingValue = "true", matchIfMissing = true)
class MediaCleanupConfig {}
