package com.landfall.module.ai.internal;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.openai.client.OpenAIClient;
import com.openai.client.okhttp.OpenAIOkHttpClient;
import com.openai.errors.OpenAIException;
import com.openai.errors.OpenAIServiceException;
import com.openai.models.chat.completions.ChatCompletion;
import com.openai.models.chat.completions.ChatCompletionCreateParams;
import com.openai.models.chat.completions.ChatCompletionMessage;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 基于官方 {@code com.openai:openai-java} SDK 的 OpenAI 兼容大模型客户端。
 *
 * <p>固定禁用自动重试（{@code maxRetries(0)}）并绑定总超时（默认 12 秒）；未配置密钥、超时、上游非 2xx
 * 或返回非合法 JSON 结构时统一抛出 {@code 503 / 60002}，日志严禁打印 {@code LLM_API_KEY}。
 */
@Component
class OpenAiSdkClient {

    private static final Logger log = LoggerFactory.getLogger(OpenAiSdkClient.class);
    private static final Pattern JSON_FENCE_PATTERN = Pattern.compile(
            "```[ \\t]*json[ \\t]*\\R(.*?)\\R[ \\t]*```[ \\t]*(?=\\R|$)", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    private final ObjectMapper objectMapper;
    private final ClientConfig defaultConfig;
    private final Object lock = new Object();
    private volatile ClientHolder activeHolder;

    OpenAiSdkClient(AiProperties aiProperties, ObjectMapper objectMapper) {
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
        this.defaultConfig = new ClientConfig(
                normalizeBaseUrl(aiProperties.baseUrl()),
                aiProperties.apiKey() == null ? "" : aiProperties.apiKey().strip(),
                aiProperties.model(),
                aiProperties.timeout());
        this.activeHolder = buildHolder(this.defaultConfig);
    }

    boolean isConfigured() {
        return activeHolder.isConfigured();
    }

    JsonNode completeJson(String systemPrompt, String userPrompt) {
        ClientHolder holder = activeHolder;
        if (!holder.isConfigured()) {
            throw new BusinessException(ErrorCode.AI_SERVICE_UNAVAILABLE);
        }
        try {
            ChatCompletionCreateParams params = ChatCompletionCreateParams.builder()
                    .model(holder.config().model())
                    .temperature(0.2)
                    .addSystemMessage(systemPrompt)
                    .addUserMessage(userPrompt)
                    .build();
            ChatCompletion completion = holder.client().chat().completions().create(params);
            List<ChatCompletion.Choice> choices = completion.choices().orElse(List.of());
            if (choices.isEmpty()) {
                log.warn("AI upstream returned empty choices");
                throw new BusinessException(ErrorCode.AI_SERVICE_UNAVAILABLE);
            }
            String content = choices.getFirst()
                    .message()
                    .flatMap(ChatCompletionMessage::content)
                    .orElse("");
            if (content.isBlank()) {
                log.warn("AI upstream returned blank completion content");
                throw new BusinessException(ErrorCode.AI_SERVICE_UNAVAILABLE);
            }
            return parseJsonObject(content);
        } catch (BusinessException ex) {
            throw ex;
        } catch (OpenAIServiceException ex) {
            log.warn("AI upstream returned HTTP error status={}", ex.statusCode());
            throw new BusinessException(ErrorCode.AI_SERVICE_UNAVAILABLE);
        } catch (OpenAIException ex) {
            restoreInterruptIfNeeded(ex);
            log.warn("AI SDK invocation failed type={}", ex.getClass().getSimpleName());
            throw new BusinessException(ErrorCode.AI_SERVICE_UNAVAILABLE);
        } catch (IOException | RuntimeException ex) {
            restoreInterruptIfNeeded(ex);
            log.warn("AI completion handling failed type={}", ex.getClass().getSimpleName());
            throw new BusinessException(ErrorCode.AI_SERVICE_UNAVAILABLE);
        }
    }

    JsonNode parseJsonObject(String rawText) throws IOException {
        String extracted = extractJsonPayload(rawText);
        JsonNode parsed = objectMapper.readTree(extracted);
        if (parsed == null || !parsed.isObject()) {
            throw new BusinessException(ErrorCode.AI_SERVICE_UNAVAILABLE);
        }
        return parsed;
    }

    static String extractJsonPayload(String rawText) {
        if (rawText == null) {
            return "";
        }
        Matcher fencedJson = JSON_FENCE_PATTERN.matcher(rawText);
        if (fencedJson.find()) {
            return fencedJson.group(1).strip();
        }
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

    void overrideForTest(String baseUrl, String apiKey, String model, Duration timeout) {
        ClientConfig nextConfig = new ClientConfig(
                normalizeBaseUrl(baseUrl),
                apiKey == null ? "" : apiKey.strip(),
                (model == null || model.isBlank()) ? defaultConfig.model() : model.strip(),
                (timeout == null || timeout.isNegative() || timeout.isZero()) ? defaultConfig.timeout() : timeout);
        swapHolder(buildHolder(nextConfig));
    }

    void resetForTest() {
        swapHolder(buildHolder(defaultConfig));
    }

    @PreDestroy
    void close() {
        synchronized (lock) {
            closeQuietly(activeHolder.client());
        }
    }

    private void swapHolder(ClientHolder nextHolder) {
        ClientHolder previous;
        synchronized (lock) {
            previous = activeHolder;
            activeHolder = nextHolder;
        }
        closeQuietly(previous.client());
    }

    private static ClientHolder buildHolder(ClientConfig config) {
        if (!config.isConfigured()) {
            return new ClientHolder(config, null);
        }
        OpenAIClient client = OpenAIOkHttpClient.builder()
                .baseUrl(config.baseUrl())
                .apiKey(config.apiKey())
                .timeout(config.timeout())
                .maxRetries(0)
                .build();
        return new ClientHolder(config, client);
    }

    private static void closeQuietly(OpenAIClient client) {
        if (client == null) {
            return;
        }
        try {
            client.close();
        } catch (RuntimeException ex) {
            log.warn(
                    "Failed to close OpenAIClient cleanly type={}",
                    ex.getClass().getSimpleName());
        }
    }

    private static void restoreInterruptIfNeeded(Throwable ex) {
        Throwable cursor = ex;
        while (cursor != null) {
            if (cursor instanceof InterruptedException) {
                Thread.currentThread().interrupt();
                return;
            }
            cursor = cursor.getCause();
        }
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

    private record ClientConfig(String baseUrl, String apiKey, String model, Duration timeout) {

        boolean isConfigured() {
            return !baseUrl.isBlank() && !apiKey.isBlank();
        }
    }

    private record ClientHolder(ClientConfig config, OpenAIClient client) {

        boolean isConfigured() {
            return config.isConfigured() && client != null;
        }
    }
}
