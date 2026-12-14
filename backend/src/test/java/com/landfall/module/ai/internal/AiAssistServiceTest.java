package com.landfall.module.ai.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.module.ai.AiProperties;
import com.landfall.module.interaction.CommentAiContentQuery;
import com.landfall.module.post.PostAiContent;
import com.landfall.module.post.PostAiContentQuery;
import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class AiAssistServiceTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void publishAssist_rejectsWhenBothTitleAndContentAreBlank() {
        OpenAiSdkClient client = mock(OpenAiSdkClient.class);
        AiQuotaService quotaService = mock(AiQuotaService.class);
        PostAiContentQuery postQuery = mock(PostAiContentQuery.class);
        CommentAiContentQuery commentQuery = mock(CommentAiContentQuery.class);
        AiAssistService service = new AiAssistService(client, quotaService, postQuery, commentQuery);

        BusinessException ex = assertThrows(
                BusinessException.class,
                () -> service.publishAssist(UUID.randomUUID(), new AiPublishAssistReq("   ", "\n\t", List.of())));
        assertEquals(ErrorCode.BAD_REQUEST, ex.getErrorCode());
        verify(quotaService, never()).consumeUserQuota(any());
        verify(client, never()).completeJson(anyString(), anyString());
    }

    @Test
    void publishAssist_truncatesCombinedInputAndNormalizesSuggestedTags() throws Exception {
        OpenAiSdkClient client = mock(OpenAiSdkClient.class);
        AiQuotaService quotaService = mock(AiQuotaService.class);
        PostAiContentQuery postQuery = mock(PostAiContentQuery.class);
        CommentAiContentQuery commentQuery = mock(CommentAiContentQuery.class);
        AiAssistService service = new AiAssistService(client, quotaService, postQuery, commentQuery);

        UUID userId = UUID.randomUUID();
        when(client.isConfigured()).thenReturn(true);
        when(quotaService.consumeUserQuota(userId)).thenReturn(29);
        when(client.completeJson(anyString(), anyString()))
                .thenReturn(
                        objectMapper.readTree(
                                """
                        {
                          "suggestedTags": [
                            "#Travel",
                            "  JAVA ",
                            "travel",
                            "超长标签超过二十个字符应当被过滤掉不应该保留",
                            "海风",
                            "日落",
                            "露营",
                            "摄影",
                            "咖啡",
                            "城市漫游",
                            "手冲",
                            "第九个标签应被截断"
                          ],
                          "polishedContent": "润色后的正文内容",
                          "summary": "一篇关于海风与咖啡的旅行记录"
                        }
                        """));

        String longContent = "海".repeat(15_000) + "TAIL_MARKER_SHOULD_BE_TRUNCATED";
        AiPublishAssistResp resp =
                service.publishAssist(userId, new AiPublishAssistReq("青岛海边日记", longContent, List.of("#travel")));

        ArgumentCaptor<String> promptCaptor = ArgumentCaptor.forClass(String.class);
        verify(client).completeJson(anyString(), promptCaptor.capture());
        assertFalse(promptCaptor.getValue().contains("TAIL_MARKER_SHOULD_BE_TRUNCATED"));
        assertTrue(promptCaptor.getValue().length() <= AiAssistService.MAX_TOTAL_INPUT_LENGTH + 128);

        assertEquals(List.of("java", "海风", "日落", "露营", "摄影", "咖啡", "城市漫游", "手冲"), resp.suggestedTags());
        assertEquals("润色后的正文内容", resp.polishedContent());
        assertEquals("一篇关于海风与咖啡的旅行记录", resp.summary());
    }

    @Test
    void summarizePost_checksVisibilityBeforeConsumingQuotaOrCallingLlm() {
        OpenAiSdkClient client = mock(OpenAiSdkClient.class);
        AiQuotaService quotaService = mock(AiQuotaService.class);
        PostAiContentQuery postQuery = mock(PostAiContentQuery.class);
        CommentAiContentQuery commentQuery = mock(CommentAiContentQuery.class);
        AiAssistService service = new AiAssistService(client, quotaService, postQuery, commentQuery);

        UUID viewerId = UUID.randomUUID();
        UUID postId = UUID.randomUUID();
        when(postQuery.getVisibleContent(viewerId, postId)).thenThrow(new BusinessException(ErrorCode.POST_NOT_FOUND));

        BusinessException ex = assertThrows(BusinessException.class, () -> service.summarizePost(viewerId, postId));
        assertEquals(ErrorCode.POST_NOT_FOUND, ex.getErrorCode());
        verify(quotaService, never()).consumeUserQuota(any());
        verify(commentQuery, never()).listVisibleCommentContents(any(), any(), anyInt());
        verify(client, never()).completeJson(anyString(), anyString());
    }

    @Test
    void summarizePost_whenNoVisibleComments_returnsDefaultCommentSummary() throws Exception {
        OpenAiSdkClient client = mock(OpenAiSdkClient.class);
        AiQuotaService quotaService = mock(AiQuotaService.class);
        PostAiContentQuery postQuery = mock(PostAiContentQuery.class);
        CommentAiContentQuery commentQuery = mock(CommentAiContentQuery.class);
        AiAssistService service = new AiAssistService(client, quotaService, postQuery, commentQuery);

        UUID viewerId = UUID.randomUUID();
        UUID postId = UUID.randomUUID();
        when(postQuery.getVisibleContent(viewerId, postId)).thenReturn(new PostAiContent(postId, "栈桥散步", "记录傍晚海风与晚霞"));
        when(client.isConfigured()).thenReturn(true);
        when(quotaService.consumeUserQuota(viewerId)).thenReturn(28);
        when(commentQuery.listVisibleCommentContents(viewerId, postId, AiAssistService.SUMMARY_COMMENT_LIMIT))
                .thenReturn(List.of());
        when(client.completeJson(anyString(), anyString()))
                .thenReturn(
                        objectMapper.readTree(
                                """
                        {
                          "postSummary": "作者记录了傍晚在栈桥散步欣赏海风与晚霞的体验。",
                          "commentSummary": "模型幻觉评论总结不应覆盖空评论兜底"
                        }
                        """));

        AiPostSummaryResp resp = service.summarizePost(viewerId, postId);
        assertEquals("作者记录了傍晚在栈桥散步欣赏海风与晚霞的体验。", resp.postSummary());
        assertEquals(AiAssistService.NO_VISIBLE_COMMENTS_SUMMARY, resp.commentSummary());
    }

    @Test
    void openAiSdkClient_unconfiguredThrows503WithoutNetworkCall() {
        OpenAiSdkClient client = new OpenAiSdkClient(defaultProperties(""), objectMapper);
        try {
            assertFalse(client.isConfigured());
            BusinessException ex = assertThrows(BusinessException.class, () -> client.completeJson("系统提示", "用户内容"));
            assertEquals(ErrorCode.AI_SERVICE_UNAVAILABLE, ex.getErrorCode());
        } finally {
            client.close();
        }
    }

    @Test
    void openAiSdkClient_handlesSuccessErrorMalformedJsonAndTimeoutWithoutRetries() throws Exception {
        AtomicReference<String> authHeader = new AtomicReference<>();
        AtomicInteger mode = new AtomicInteger(0);
        AtomicInteger hits = new AtomicInteger(0);

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            hits.incrementAndGet();
            authHeader.set(exchange.getRequestHeaders().getFirst("Authorization"));
            exchange.getRequestBody().readAllBytes();
            int currentMode = mode.get();
            int status = 200;
            String body;
            if (currentMode == 0) {
                body = wrapCompletion("```json\n{\"postSummary\":\"海风纪行\",\"commentSummary\":\"一致好评\"}\n```");
            } else if (currentMode == 1) {
                status = 500;
                body = "{\"error\":{\"message\":\"upstream failure\"}}";
            } else if (currentMode == 2) {
                body = wrapCompletion("not-valid-json");
            } else {
                try {
                    Thread.sleep(700L);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
                body = wrapCompletion("{\"postSummary\":\"too late\",\"commentSummary\":\"too late\"}");
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();

        OpenAiSdkClient client = new OpenAiSdkClient(defaultProperties(""), objectMapper);
        try {
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
            client.overrideForTest(baseUrl, "sk-unit-test", "deepseek-chat", Duration.ofMillis(250));
            assertTrue(client.isConfigured());

            // 1. 正常返回并剥离 Markdown 代码围栏
            JsonNode ok = client.completeJson("系统提示", "用户内容");
            assertEquals("Bearer sk-unit-test", authHeader.get());
            assertEquals("海风纪行", ok.path("postSummary").asText());
            assertEquals(1, hits.get());

            // 2. 上游 500 立即降级 503 且零自动重试
            mode.set(1);
            hits.set(0);
            BusinessException httpEx = assertThrows(BusinessException.class, () -> client.completeJson("系统提示", "用户内容"));
            assertEquals(ErrorCode.AI_SERVICE_UNAVAILABLE, httpEx.getErrorCode());
            assertEquals(1, hits.get());

            // 3. 返回结构异常降级 503 且零自动重试
            mode.set(2);
            hits.set(0);
            BusinessException malformedEx =
                    assertThrows(BusinessException.class, () -> client.completeJson("系统提示", "用户内容"));
            assertEquals(ErrorCode.AI_SERVICE_UNAVAILABLE, malformedEx.getErrorCode());
            assertEquals(1, hits.get());

            // 4. 上游超时降级 503 且零自动重试
            mode.set(3);
            hits.set(0);
            BusinessException timeoutEx =
                    assertThrows(BusinessException.class, () -> client.completeJson("系统提示", "用户内容"));
            assertEquals(ErrorCode.AI_SERVICE_UNAVAILABLE, timeoutEx.getErrorCode());
            assertEquals(1, hits.get());
        } finally {
            client.close();
            server.stop(0);
        }
    }

    private String wrapCompletion(String content) {
        try {
            return objectMapper.writeValueAsString(Map.of(
                    "id",
                    "chatcmpl-unit-test",
                    "object",
                    "chat.completion",
                    "created",
                    1734145200L,
                    "model",
                    "deepseek-chat",
                    "choices",
                    List.of(Map.of(
                            "index",
                            0,
                            "message",
                            Map.of("role", "assistant", "content", content),
                            "finish_reason",
                            "stop"))));
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static AiProperties defaultProperties(String apiKey) {
        return new AiProperties("https://api.deepseek.com/v1", apiKey, "deepseek-chat", 30, Duration.ofSeconds(12));
    }
}
