package com.landfall.module.ai.internal;

import com.landfall.module.ai.AiProperties;
import java.util.concurrent.Executor;
import java.util.concurrent.ThreadPoolExecutor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

@Configuration
@EnableAsync
@EnableScheduling
class AiConfig {

    static final String AUDIT_EXECUTOR_BEAN = "aiAuditExecutor";

    @Bean(name = AUDIT_EXECUTOR_BEAN)
    Executor aiAuditExecutor(AiProperties aiProperties) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        int threads = aiProperties.auditExecutorThreads();
        executor.setCorePoolSize(threads);
        executor.setMaxPoolSize(Math.max(2, threads * 2));
        executor.setQueueCapacity(200);
        executor.setThreadNamePrefix("ai-audit-");
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(5);
        // 队列打满时直接丢弃，由定时补偿任务捞回重审，绝不阻塞前台发帖/评论线程。
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.DiscardPolicy());
        executor.initialize();
        return executor;
    }
}
