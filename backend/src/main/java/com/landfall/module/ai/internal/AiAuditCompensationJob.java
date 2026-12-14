package com.landfall.module.ai.internal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 异步 AI 审核超时补偿定时任务：捞回长期停留 {@code PENDING_AI} 的非私密有效作品与评论，
 * 避免进程重启或线程池拒绝导致内容永久卡在 {@code PENDING_AI}。
 */
@Component
@ConditionalOnProperty(name = "landfall.ai.audit-compensation-enabled", havingValue = "true", matchIfMissing = true)
class AiAuditCompensationJob {

    private static final Logger log = LoggerFactory.getLogger(AiAuditCompensationJob.class);

    private final AiComplianceAuditService aiComplianceAuditService;

    AiAuditCompensationJob(AiComplianceAuditService aiComplianceAuditService) {
        this.aiComplianceAuditService = aiComplianceAuditService;
    }

    @Scheduled(fixedDelayString = "${landfall.ai.audit-compensation-interval-ms:60000}")
    void runCompensation() {
        int processed = aiComplianceAuditService.compensatePendingAudits();
        if (processed > 0) {
            log.info("AI 审核定时补偿处理完成 count={}", processed);
        }
    }
}
