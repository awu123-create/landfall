package com.landfall.module.ai;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Positive;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * 大模型 OpenAI 兼容接口与用户每日配额配置（{@code landfall.ai.*}）。
 *
 * <p>缺省值经 {@code @DefaultValue} 绑定生效；显式传入非正配额或超时会在 {@code @Validated} 下启动失败，
 * 不做静默回退。空 API key 合法，表示 AI 能力降级不可用。
 */
@Validated
@ConfigurationProperties(prefix = "landfall.ai")
public record AiProperties(
        @DefaultValue("https://api.deepseek.com/v1") String baseUrl,
        String apiKey,
        @DefaultValue("deepseek-chat") String model,
        @DefaultValue("30") @Positive int dailyUserLimit,
        @DefaultValue("12s") Duration timeout) {

    private static final String DEFAULT_BASE_URL = "https://api.deepseek.com/v1";
    private static final String DEFAULT_MODEL = "deepseek-chat";

    public AiProperties {
        baseUrl = (baseUrl == null || baseUrl.isBlank()) ? DEFAULT_BASE_URL : baseUrl.strip();
        apiKey = apiKey == null ? "" : apiKey.strip();
        model = (model == null || model.isBlank()) ? DEFAULT_MODEL : model.strip();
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
