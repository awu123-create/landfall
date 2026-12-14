package com.landfall.module.ai.internal;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.landfall.module.ai.AiProperties;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 兼容 OpenAI Chat Completions 协议的大模型客户端。
 *
 * <p>默认通过配置绑定端点、密钥与超时；未启用或密钥为空时在发起请求前直接标记不可用，
 * 上游超时、非 2xx 或非合法 JSON 响应统一转为 {@link AiClientException} 供调用方降级。
 */
@Component
class OpenAiCompatibleClient {

    private static final Logger log = LoggerFactory.getLogger(OpenAiCompatibleClient.class);

    private final ObjectMapper objectMapper;
    private final ClientSettings defaultSettings;
    private final HttpClient httpClient;
    private volatile ClientSettings runtimeSettings;

    OpenAiCompatibleClient(AiProperties aiProperties, ObjectMapper objectMapper) {
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
        this.defaultSettings = new ClientSettings(
                aiProperties.enabled(),
                normalizeBaseUrl(aiProperties.baseUrl()),
                aiProperties.apiKey() == null ? "" : aiProperties.apiKey().strip(),
                aiProperties.model(),
                aiProperties.timeout());
        this.runtimeSettings = this.defaultSettings;
        this.httpClient =
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    }

    boolean isAvailable() {
        ClientSettings settings = runtimeSettings;
        return settings.enabled()
                && !settings.baseUrl().isBlank()
                && !settings.apiKey().isBlank();
    }

    String currentModel() {
        return runtimeSettings.model();
    }

    JsonNode completeJson(String systemPrompt, String userPrompt) {
        ClientSettings settings = runtimeSettings;
        if (!isAvailableSettings(settings)) {
            throw new AiClientException(AiClientException.Reason.UNAVAILABLE, "AI 服务未配置或已关闭");
        }
        try {
            String endpoint = settings.baseUrl() + "/chat/completions";
            Map<String, Object> payload = Map.of(
                    "model",
                    settings.model(),
                    "temperature",
                    0.2,
                    "response_format",
                    Map.of("type", "json_object"),
                    "messages",
                    List.of(
                            Map.of("role", "system", "content", systemPrompt),
                            Map.of("role", "user", "content", userPrompt)));
            String bodyJson = objectMapper.writeValueAsString(payload);
            HttpRequest request = HttpRequest.newBuilder(URI.create(endpoint))
                    .timeout(settings.timeout())
                    .header("Authorization", "Bearer " + settings.apiKey())
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(bodyJson, StandardCharsets.UTF_8))
                    .build();

            HttpResponse<String> response =
                    httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                log.warn("AI upstream returned status={} body={}", response.statusCode(), snippet(response.body()));
                throw new AiClientException(
                        AiClientException.Reason.UPSTREAM_FAILURE, "AI 上游返回异常状态码: " + response.statusCode());
            }
            return parseCompletionContent(response.body());
        } catch (AiClientException ex) {
            throw ex;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AiClientException(AiClientException.Reason.UPSTREAM_FAILURE, "AI 请求被中断", ex);
        } catch (IOException | IllegalArgumentException ex) {
            log.warn("AI upstream request failed: {}", ex.getMessage());
            throw new AiClientException(AiClientException.Reason.UPSTREAM_FAILURE, "AI 上游调用失败", ex);
        }
    }

    JsonNode parseCompletionContent(String rawResponseBody) throws IOException {
        JsonNode root = objectMapper.readTree(rawResponseBody);
        JsonNode contentNode = root.path("choices").path(0).path("message").path("content");
        if (!contentNode.isTextual() || contentNode.asText().isBlank()) {
            throw new AiClientException(
                    AiClientException.Reason.UPSTREAM_FAILURE, "AI 响应缺少 choices[0].message.content");
        }
        String extracted = extractJsonPayload(contentNode.asText());
        JsonNode parsed = objectMapper.readTree(extracted);
        if (!parsed.isObject()) {
            throw new AiClientException(AiClientException.Reason.UPSTREAM_FAILURE, "AI 返回内容不是 JSON 对象");
        }
        return parsed;
    }

    static String extractJsonPayload(String rawText) {
        String trimmed = rawText.strip();
        if (trimmed.startsWith("```")) {
            int firstNewline = trimmed.indexOf('\n');
            if (firstNewline >= 0) {
                trimmed = trimmed.substring(firstNewline + 1);
            }
            int lastFence = trimmed.lastIndexOf("```");
            if (lastFence >= 0) {
                trimmed = trimmed.substring(0, lastFence);
            }
            trimmed = trimmed.strip();
        }
        int start = trimmed.indexOf('{');
        int end = trimmed.lastIndexOf('}');
        if (start >= 0 && end > start) {
            return trimmed.substring(start, end + 1);
        }
        return trimmed;
    }

    void overrideSettingsForTest(boolean enabled, String baseUrl, String apiKey, String model, Duration timeout) {
        this.runtimeSettings = new ClientSettings(
                enabled,
                normalizeBaseUrl(baseUrl),
                apiKey == null ? "" : apiKey.strip(),
                model == null || model.isBlank() ? defaultSettings.model() : model,
                timeout == null ? defaultSettings.timeout() : timeout);
    }

    void resetSettingsForTest() {
        this.runtimeSettings = this.defaultSettings;
    }

    private static boolean isAvailableSettings(ClientSettings settings) {
        return settings.enabled()
                && !settings.baseUrl().isBlank()
                && !settings.apiKey().isBlank();
    }

    private static String normalizeBaseUrl(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String trimmed = raw.strip();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    private static String snippet(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.length() <= 200 ? raw : raw.substring(0, 200);
    }

    private record ClientSettings(boolean enabled, String baseUrl, String apiKey, String model, Duration timeout) {}

    static final class AiClientException extends RuntimeException {

        enum Reason {
            UNAVAILABLE,
            UPSTREAM_FAILURE
        }

        private final Reason reason;

        AiClientException(Reason reason, String message) {
            super(message);
            this.reason = reason;
        }

        AiClientException(Reason reason, String message, Throwable cause) {
            super(message, cause);
            this.reason = reason;
        }

        Reason reason() {
            return reason;
        }
    }
}
