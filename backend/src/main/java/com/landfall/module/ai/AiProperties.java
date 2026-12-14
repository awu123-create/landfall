package com.landfall.module.ai;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** 大模型 OpenAI 兼容接口与用户每日配额配置。 */
@ConfigurationProperties(prefix = "landfall.ai")
public record AiProperties(String baseUrl, String apiKey, String model, int dailyUserLimit, Duration timeout) {

    private static final String DEFAULT_BASE_URL = "https://api.deepseek.com/v1";
    private static final String DEFAULT_MODEL = "deepseek-chat";
    private static final int DEFAULT_DAILY_USER_LIMIT = 30;
    private static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(12);

    public AiProperties {
        baseUrl = (baseUrl == null || baseUrl.isBlank()) ? DEFAULT_BASE_URL : baseUrl.strip();
        apiKey = apiKey == null ? "" : apiKey.strip();
        model = (model == null || model.isBlank()) ? DEFAULT_MODEL : model.strip();
        dailyUserLimit = dailyUserLimit <= 0 ? DEFAULT_DAILY_USER_LIMIT : dailyUserLimit;
        timeout = (timeout == null || timeout.isNegative() || timeout.isZero()) ? DEFAULT_TIMEOUT : timeout;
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
