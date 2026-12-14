package com.landfall.module.ai;

import jakarta.validation.constraints.Positive;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * 大模型 AI 扩展与合规复审参数配置。
 *
 * <p>默认通过 OpenAI 兼容协议接入；未配置 {@code apiKey} 或 {@code enabled = false} 时，
 * 用户交互助手与详情总结返回 {@code 503 / 60002} 降级提示，异步合规审核自动转入 {@code MANUAL_REVIEW}，
 * 保障社区发帖、评论与浏览主链路完全可用。
 */
@Validated
@ConfigurationProperties(prefix = "landfall.ai")
public record AiProperties(
        @DefaultValue("true") boolean enabled,
        @DefaultValue("https://api.openai.com/v1") String baseUrl,
        @DefaultValue("") String apiKey,
        @DefaultValue("gpt-4o-mini") String model,
        @DefaultValue("15s") Duration timeout,
        @DefaultValue("30") @Positive int userDailyLimit,
        @DefaultValue("500") @Positive int systemDailyLimit,
        @DefaultValue("2") @Positive int auditExecutorThreads,
        @DefaultValue("50") @Positive int auditCompensationBatchSize,
        @DefaultValue("30") @Positive int auditCompensationStaleSeconds,
        @DefaultValue("true") boolean asyncAuditEnabled,
        @DefaultValue("true") boolean auditCompensationEnabled) {}
