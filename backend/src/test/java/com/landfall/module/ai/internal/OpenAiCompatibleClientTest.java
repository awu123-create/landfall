package com.landfall.module.ai.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.landfall.module.ai.AiProperties;
import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class OpenAiCompatibleClientTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void extractJsonPayload_stripsMarkdownFenceAndSurroundingText() {
        String fenced =
                """
                以下是分析结果：
                ```json
                {"decision": "PASS", "reason": "内容正常"}
                ```
                谢谢使用
                """;
        String extracted = OpenAiCompatibleClient.extractJsonPayload(fenced);
        assertEquals("{\"decision\": \"PASS\", \"reason\": \"内容正常\"}", extracted);
    }

    @Test
    void completeJson_whenUnconfigured_throwsUnavailableWithoutNetworkCall() {
        OpenAiCompatibleClient client = new OpenAiCompatibleClient(defaultProperties(""), objectMapper);
        assertFalse(client.isAvailable());

        OpenAiCompatibleClient.AiClientException ex =
                assertThrows(OpenAiCompatibleClient.AiClientException.class, () -> client.completeJson("sys", "user"));
        assertEquals(OpenAiCompatibleClient.AiClientException.Reason.UNAVAILABLE, ex.reason());
    }

    @Test
    void completeJson_callsOpenAiCompatibleEndpointAndParsesStructuredJson() throws Exception {
        AtomicReference<String> authHeader = new AtomicReference<>();
        AtomicReference<String> capturedBody = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            authHeader.set(exchange.getRequestHeaders().getFirst("Authorization"));
            capturedBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            String completion = objectMapper.writeValueAsString(Map.of(
                    "choices",
                    java.util.List.of(Map.of(
                            "message", Map.of("content", "```json\n{\"suggestedTags\":[\"旅行\",\"摄影\"]}\n```")))));
            byte[] bytes = completion.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
        try {
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
            OpenAiCompatibleClient client = new OpenAiCompatibleClient(defaultProperties(""), objectMapper);
            client.overrideSettingsForTest(true, baseUrl, "sk-local-test", "gpt-test", Duration.ofSeconds(3));
            assertTrue(client.isAvailable());

            JsonNode result = client.completeJson("system prompt", "user prompt");
            assertEquals("Bearer sk-local-test", authHeader.get());
            assertTrue(capturedBody.get().contains("\"model\":\"gpt-test\""));
            assertEquals("旅行", result.path("suggestedTags").get(0).asText());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void completeJson_onHttpErrorOrTimeout_throwsUpstreamFailure() throws Exception {
        AtomicInteger statusToReturn = new AtomicInteger(503);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            if (statusToReturn.get() == 0) {
                try {
                    Thread.sleep(600);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }
            byte[] bytes = "{\"error\":\"busy\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(statusToReturn.get() == 0 ? 200 : statusToReturn.get(), bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
        try {
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
            OpenAiCompatibleClient client = new OpenAiCompatibleClient(defaultProperties(""), objectMapper);
            client.overrideSettingsForTest(true, baseUrl, "sk-local-test", "gpt-test", Duration.ofMillis(200));

            OpenAiCompatibleClient.AiClientException httpEx = assertThrows(
                    OpenAiCompatibleClient.AiClientException.class, () -> client.completeJson("sys", "usr"));
            assertEquals(OpenAiCompatibleClient.AiClientException.Reason.UPSTREAM_FAILURE, httpEx.reason());

            statusToReturn.set(0);
            OpenAiCompatibleClient.AiClientException timeoutEx = assertThrows(
                    OpenAiCompatibleClient.AiClientException.class, () -> client.completeJson("sys", "usr"));
            assertEquals(OpenAiCompatibleClient.AiClientException.Reason.UPSTREAM_FAILURE, timeoutEx.reason());
        } finally {
            server.stop(0);
        }
    }

    private static AiProperties defaultProperties(String apiKey) {
        return new AiProperties(
                true,
                "https://api.openai.com/v1",
                apiKey,
                "gpt-4o-mini",
                Duration.ofSeconds(5),
                30,
                500,
                2,
                50,
                30,
                true,
                true);
    }
}
