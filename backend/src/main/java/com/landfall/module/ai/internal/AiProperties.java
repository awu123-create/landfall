package com.landfall.module.ai.internal;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import java.time.Duration;
import java.util.Objects;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * 大模型 OpenAI 兼容接口与用户每日配额配置（{@code landfall.ai.*}）。
 *
 * <p>缺省值写在 {@code application.yml}，{@code @DefaultValue} 仅用于无 YAML 的切片单测对齐；
 * 显式传入空白 baseUrl/model、非正配额或超时会在 {@code @Validated} 下启动失败，不做静默回退。
 * 空 API key 合法，表示 AI 能力降级不可用。
 */
@Validated
@ConfigurationProperties(prefix = "landfall.ai")
record AiProperties(
        @DefaultValue("https://api.deepseek.com/v1") @NotBlank String baseUrl,
        String apiKey,
        @DefaultValue("deepseek-flash") @NotBlank String model,
        @DefaultValue("30") @Positive int dailyUserLimit,
        @DefaultValue("12s") Duration timeout) {

    private static final String DEFAULT_BASE_URL = "https://api.deepseek.com/v1";
    private static final String DEFAULT_MODEL = "deepseek-flash";
    private static final int DEFAULT_DAILY_USER_LIMIT = 30;
    private static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(12);

    AiProperties {
        baseUrl = baseUrl == null ? null : baseUrl.strip();
        apiKey = apiKey == null ? "" : apiKey.strip();
        model = model == null ? null : model.strip();
        timeout = Objects.requireNonNull(timeout, "timeout must not be null");
    }

    static AiProperties defaultsWithApiKey(String apiKey) {
        return new AiProperties(DEFAULT_BASE_URL, apiKey, DEFAULT_MODEL, DEFAULT_DAILY_USER_LIMIT, DEFAULT_TIMEOUT);
    }

    @AssertTrue(message = "landfall.ai.timeout must be positive") public boolean isTimeoutPositive() {
        return timeout != null && timeout.isPositive();
    }

    @Override
    public String toString() {
        return "AiProperties[baseUrl="
                + baseUrl
                + ", apiKey=***, model="
                + model
                + ", dailyUserLimit="
                + dailyUserLimit
                + ", timeout="
                + timeout
                + "]";
    }
}
