package com.landfall.module.ai.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.module.interaction.CommentAiContentQuery;
import com.landfall.module.moderation.SensitiveCheckResult;
import com.landfall.module.moderation.SensitiveWordGuard;
import com.landfall.module.moderation.SensitiveWordLevel;
import com.landfall.module.moderation.SensitiveWordMatch;
import com.landfall.module.post.PostAiContent;
import com.landfall.module.post.PostAiContentQuery;
import com.sun.net.httpserver.HttpServer;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;

class AiAssistServiceTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void publishAssist_rejectsWhenBothTitleAndContentAreBlank() {
        OpenAiSdkClient client = mock(OpenAiSdkClient.class);
        AiQuotaService quotaService = mock(AiQuotaService.class);
        PostAiContentQuery postQuery = mock(PostAiContentQuery.class);
        CommentAiContentQuery commentQuery = mock(CommentAiContentQuery.class);
        AiAssistService service = new AiAssistService(client, quotaService, postQuery, commentQuery, cleanGuard());

        BusinessException ex = assertThrows(
                BusinessException.class,
                () -> service.publishAssist(UUID.randomUUID(), new AiPublishAssistReq("   ", "\n\t", List.of())));
        assertEquals(ErrorCode.BAD_REQUEST, ex.getErrorCode());
        verify(quotaService, never()).reserveUserQuota(any());
        verify(quotaService, never()).refundUserQuota(any());
        verify(client, never()).completeJson(anyString(), anyString());
    }

    @Test
    void publishAssistReq_validatesExistingTagsCountElementBlankAndUtf16Length() {
        try (ValidatorFactory factory = Validation.buildDefaultValidatorFactory()) {
            Validator validator = factory.getValidator();
            assertTrue(
                    validator.validate(new AiPublishAssistReq("标题", "正文", null)).isEmpty());
            assertTrue(validator
                    .validate(new AiPublishAssistReq("标题", "正文", List.of("标".repeat(50))))
                    .isEmpty());
            assertTrue(validator
                    .validate(new AiPublishAssistReq("标题", "正文", List.of("😀".repeat(25))))
                    .isEmpty());
            assertFalse(validator
                    .validate(new AiPublishAssistReq("标题", "正文", List.of("标".repeat(51))))
                    .isEmpty());
            assertFalse(validator
                    .validate(new AiPublishAssistReq("标题", "正文", List.of("😀".repeat(26))))
                    .isEmpty());
            assertFalse(validator
                    .validate(new AiPublishAssistReq("标题", "正文", List.of("   ")))
                    .isEmpty());
            List<String> elevenTags = new ArrayList<>();
            for (int i = 0; i < 11; i++) {
                elevenTags.add("标签" + i);
            }
            assertFalse(validator
                    .validate(new AiPublishAssistReq("标题", "正文", elevenTags))
                    .isEmpty());
        }
    }

    @Test
    void publishAssist_truncatesCombinedInputAndNormalizesSuggestedTags() throws Exception {
        OpenAiSdkClient client = mock(OpenAiSdkClient.class);
        AiQuotaService quotaService = mock(AiQuotaService.class);
        PostAiContentQuery postQuery = mock(PostAiContentQuery.class);
        CommentAiContentQuery commentQuery = mock(CommentAiContentQuery.class);
        AiAssistService service = new AiAssistService(client, quotaService, postQuery, commentQuery, cleanGuard());

        UUID userId = UUID.randomUUID();
        AiQuotaService.QuotaReservation reservation = reservation();
        when(client.isConfigured()).thenReturn(true);
        when(quotaService.reserveUserQuota(userId)).thenReturn(reservation);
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
        assertNoUnpairedSurrogates(promptCaptor.getValue());

        assertEquals(List.of("java", "海风", "日落", "露营", "摄影", "咖啡", "城市漫游", "手冲"), resp.suggestedTags());
        assertEquals("润色后的正文内容", resp.polishedContent());
        assertEquals("一篇关于海风与咖啡的旅行记录", resp.summary());
        verify(quotaService).reserveUserQuota(userId);
        verify(quotaService, never()).refundUserQuota(any());
    }

    @Test
    void publishAssist_keepsTwentyCodePointEmojiTagAndDropsTwentyOne() throws Exception {
        OpenAiSdkClient client = mock(OpenAiSdkClient.class);
        AiQuotaService quotaService = mock(AiQuotaService.class);
        PostAiContentQuery postQuery = mock(PostAiContentQuery.class);
        CommentAiContentQuery commentQuery = mock(CommentAiContentQuery.class);
        AiAssistService service = new AiAssistService(client, quotaService, postQuery, commentQuery, cleanGuard());

        UUID userId = UUID.randomUUID();
        String twentyEmoji = "😀".repeat(20);
        String twentyOneEmoji = "😀".repeat(21);
        when(client.isConfigured()).thenReturn(true);
        when(quotaService.reserveUserQuota(userId)).thenReturn(reservation());
        when(client.completeJson(anyString(), anyString()))
                .thenReturn(objectMapper.readTree(objectMapper.writeValueAsString(Map.of(
                        "suggestedTags",
                        List.of(twentyEmoji, twentyOneEmoji),
                        "polishedContent",
                        "润色正文",
                        "summary",
                        "摘要"))));

        AiPublishAssistResp resp = service.publishAssist(userId, new AiPublishAssistReq("标题", "正文", List.of()));

        assertEquals(List.of(twentyEmoji), resp.suggestedTags());
    }

    @Test
    void publishAssist_truncatesTitleByCodePointsWithoutLoneSurrogate() throws Exception {
        OpenAiSdkClient client = mock(OpenAiSdkClient.class);
        AiQuotaService quotaService = mock(AiQuotaService.class);
        PostAiContentQuery postQuery = mock(PostAiContentQuery.class);
        CommentAiContentQuery commentQuery = mock(CommentAiContentQuery.class);
        AiAssistService service = new AiAssistService(client, quotaService, postQuery, commentQuery, cleanGuard());

        UUID userId = UUID.randomUUID();
        when(client.isConfigured()).thenReturn(true);
        when(quotaService.reserveUserQuota(userId)).thenReturn(reservation());
        when(client.completeJson(anyString(), anyString())).thenReturn(validPublishResponse());
        String title = "a".repeat(11_999) + "😀" + "TAIL";

        service.publishAssist(userId, new AiPublishAssistReq(title, "正文内容", List.of()));

        String prompt = capturedUserPrompt(client);
        assertNoUnpairedSurrogates(prompt);
        assertTrue(prompt.contains("😀"));
        assertFalse(prompt.contains("TAIL"));
    }

    @Test
    void publishAssist_truncatesContentByCodePointsWithoutLoneSurrogate() throws Exception {
        OpenAiSdkClient client = mock(OpenAiSdkClient.class);
        AiQuotaService quotaService = mock(AiQuotaService.class);
        PostAiContentQuery postQuery = mock(PostAiContentQuery.class);
        CommentAiContentQuery commentQuery = mock(CommentAiContentQuery.class);
        AiAssistService service = new AiAssistService(client, quotaService, postQuery, commentQuery, cleanGuard());

        UUID userId = UUID.randomUUID();
        when(client.isConfigured()).thenReturn(true);
        when(quotaService.reserveUserQuota(userId)).thenReturn(reservation());
        when(client.completeJson(anyString(), anyString())).thenReturn(validPublishResponse());
        String title = "标题";
        String content = "a".repeat(11_997) + "😀" + "TAIL";

        service.publishAssist(userId, new AiPublishAssistReq(title, content, List.of()));

        String prompt = capturedUserPrompt(client);
        assertNoUnpairedSurrogates(prompt);
        assertTrue(prompt.contains("😀"));
        assertFalse(prompt.contains("TAIL"));
    }

    @Test
    void summarizePost_truncatesCommentByCodePointsWithoutLoneSurrogate() throws Exception {
        OpenAiSdkClient client = mock(OpenAiSdkClient.class);
        AiQuotaService quotaService = mock(AiQuotaService.class);
        PostAiContentQuery postQuery = mock(PostAiContentQuery.class);
        CommentAiContentQuery commentQuery = mock(CommentAiContentQuery.class);
        AiAssistService service = new AiAssistService(client, quotaService, postQuery, commentQuery, cleanGuard());

        UUID viewerId = UUID.randomUUID();
        UUID postId = UUID.randomUUID();
        String comment = "a".repeat(11_999) + "😀" + "TAIL";
        when(postQuery.getVisibleContent(viewerId, postId)).thenReturn(new PostAiContent(postId, "标题", "正文"));
        when(client.isConfigured()).thenReturn(true);
        when(quotaService.reserveUserQuota(viewerId)).thenReturn(reservation());
        when(commentQuery.listVisibleCommentContents(viewerId, postId, AiAssistService.SUMMARY_COMMENT_LIMIT))
                .thenReturn(List.of(comment));
        when(client.completeJson(anyString(), anyString()))
                .thenReturn(objectMapper.readTree("{\"postSummary\":\"正文总结\",\"commentSummary\":\"评论总结\"}"));

        service.summarizePost(viewerId, postId);

        ArgumentCaptor<String> promptCaptor = ArgumentCaptor.forClass(String.class);
        verify(client).completeJson(anyString(), promptCaptor.capture());
        String prompt = promptCaptor.getValue();
        assertNoUnpairedSurrogates(prompt);
        assertTrue(prompt.contains("😀"));
        assertFalse(prompt.contains("TAIL"));
        verify(quotaService, never()).refundUserQuota(any());
    }

    @Test
    void publishAssist_refundsQuotaWhenUpstreamThrows() {
        OpenAiSdkClient client = mock(OpenAiSdkClient.class);
        AiQuotaService quotaService = mock(AiQuotaService.class);
        PostAiContentQuery postQuery = mock(PostAiContentQuery.class);
        CommentAiContentQuery commentQuery = mock(CommentAiContentQuery.class);
        AiAssistService service = new AiAssistService(client, quotaService, postQuery, commentQuery, cleanGuard());

        UUID userId = UUID.randomUUID();
        AiQuotaService.QuotaReservation reservation = reservation();
        when(client.isConfigured()).thenReturn(true);
        when(quotaService.reserveUserQuota(userId)).thenReturn(reservation);
        when(client.completeJson(anyString(), anyString())).thenThrow(new IllegalStateException("upstream boom"));

        IllegalStateException ex = assertThrows(
                IllegalStateException.class,
                () -> service.publishAssist(userId, new AiPublishAssistReq("标题", "正文", List.of())));
        assertEquals("upstream boom", ex.getMessage());
        verify(quotaService).refundUserQuota(reservation);
    }

    @ParameterizedTest
    @EnumSource(SensitiveWordLevel.class)
    void publishAssist_refundsAndReturnsUnavailableWhenOutputHitsSensitiveWord(SensitiveWordLevel level)
            throws Exception {
        OpenAiSdkClient client = mock(OpenAiSdkClient.class);
        AiQuotaService quotaService = mock(AiQuotaService.class);
        PostAiContentQuery postQuery = mock(PostAiContentQuery.class);
        CommentAiContentQuery commentQuery = mock(CommentAiContentQuery.class);
        SensitiveWordGuard guard =
                new SensitiveWordGuard(texts -> SensitiveCheckResult.of(List.of(new SensitiveWordMatch("敏感词", level))));
        AiAssistService service = new AiAssistService(client, quotaService, postQuery, commentQuery, guard);

        UUID userId = UUID.randomUUID();
        AiQuotaService.QuotaReservation reservation = reservation();
        when(client.isConfigured()).thenReturn(true);
        when(quotaService.reserveUserQuota(userId)).thenReturn(reservation);
        when(client.completeJson(anyString(), anyString()))
                .thenReturn(objectMapper.readTree(
                        "{\"suggestedTags\":[\"海风\"],\"polishedContent\":\"含敏感词的正文\",\"summary\":\"摘要\"}"));

        BusinessException ex = assertThrows(
                BusinessException.class,
                () -> service.publishAssist(userId, new AiPublishAssistReq("标题", "正文", List.of())));
        assertEquals(ErrorCode.AI_SERVICE_UNAVAILABLE, ex.getErrorCode());
        assertFalse(ex.getMessage().contains("敏感词"));
        verify(quotaService).refundUserQuota(reservation);
    }

    @Test
    void summarizePost_refundsAndReturnsUnavailableWhenOutputHitsSensitiveWord() throws Exception {
        OpenAiSdkClient client = mock(OpenAiSdkClient.class);
        AiQuotaService quotaService = mock(AiQuotaService.class);
        PostAiContentQuery postQuery = mock(PostAiContentQuery.class);
        CommentAiContentQuery commentQuery = mock(CommentAiContentQuery.class);
        SensitiveWordGuard guard = new SensitiveWordGuard(
                texts -> SensitiveCheckResult.of(List.of(new SensitiveWordMatch("敏感词", SensitiveWordLevel.HIGH))));
        AiAssistService service = new AiAssistService(client, quotaService, postQuery, commentQuery, guard);

        UUID viewerId = UUID.randomUUID();
        UUID postId = UUID.randomUUID();
        AiQuotaService.QuotaReservation reservation = reservation();
        when(postQuery.getVisibleContent(viewerId, postId)).thenReturn(new PostAiContent(postId, "标题", "正文"));
        when(client.isConfigured()).thenReturn(true);
        when(quotaService.reserveUserQuota(viewerId)).thenReturn(reservation);
        when(commentQuery.listVisibleCommentContents(viewerId, postId, AiAssistService.SUMMARY_COMMENT_LIMIT))
                .thenReturn(List.of("正常评论"));
        when(client.completeJson(anyString(), anyString()))
                .thenReturn(objectMapper.readTree("{\"postSummary\":\"正常正文总结\",\"commentSummary\":\"含敏感词的评论总结\"}"));

        BusinessException ex = assertThrows(BusinessException.class, () -> service.summarizePost(viewerId, postId));
        assertEquals(ErrorCode.AI_SERVICE_UNAVAILABLE, ex.getErrorCode());
        assertFalse(ex.getMessage().contains("敏感词"));
        verify(quotaService).refundUserQuota(reservation);
    }

    @Test
    void publishAssist_refundsQuotaWhenErrorThrown() {
        OpenAiSdkClient client = mock(OpenAiSdkClient.class);
        AiQuotaService quotaService = mock(AiQuotaService.class);
        PostAiContentQuery postQuery = mock(PostAiContentQuery.class);
        CommentAiContentQuery commentQuery = mock(CommentAiContentQuery.class);
        AiAssistService service = new AiAssistService(client, quotaService, postQuery, commentQuery, cleanGuard());

        UUID userId = UUID.randomUUID();
        AiQuotaService.QuotaReservation reservation = reservation();
        when(client.isConfigured()).thenReturn(true);
        when(quotaService.reserveUserQuota(userId)).thenReturn(reservation);
        when(client.completeJson(anyString(), anyString())).thenThrow(new AssertionError("fatal error"));

        assertThrows(
                AssertionError.class,
                () -> service.publishAssist(userId, new AiPublishAssistReq("标题", "正文", List.of())));
        verify(quotaService).refundUserQuota(reservation);
    }

    @Test
    void publishAssist_doesNotLetRefundFailureMaskOriginalException() {
        OpenAiSdkClient client = mock(OpenAiSdkClient.class);
        AiQuotaService quotaService = mock(AiQuotaService.class);
        PostAiContentQuery postQuery = mock(PostAiContentQuery.class);
        CommentAiContentQuery commentQuery = mock(CommentAiContentQuery.class);
        AiAssistService service = new AiAssistService(client, quotaService, postQuery, commentQuery, cleanGuard());

        UUID userId = UUID.randomUUID();
        AiQuotaService.QuotaReservation reservation = reservation();
        when(client.isConfigured()).thenReturn(true);
        when(quotaService.reserveUserQuota(userId)).thenReturn(reservation);
        when(client.completeJson(anyString(), anyString())).thenThrow(new IllegalStateException("original failure"));
        doThrow(new RuntimeException("refund failure")).when(quotaService).refundUserQuota(reservation);

        IllegalStateException ex = assertThrows(
                IllegalStateException.class,
                () -> service.publishAssist(userId, new AiPublishAssistReq("标题", "正文", List.of())));
        assertEquals("original failure", ex.getMessage());
        verify(quotaService).refundUserQuota(reservation);
    }

    @Test
    void publishAssist_clearsInterruptDuringRefundAndRestoresAfterFailure() {
        OpenAiSdkClient client = mock(OpenAiSdkClient.class);
        AiQuotaService quotaService = mock(AiQuotaService.class);
        PostAiContentQuery postQuery = mock(PostAiContentQuery.class);
        CommentAiContentQuery commentQuery = mock(CommentAiContentQuery.class);
        AiAssistService service = new AiAssistService(client, quotaService, postQuery, commentQuery, cleanGuard());

        UUID userId = UUID.randomUUID();
        AiQuotaService.QuotaReservation reservation = reservation();
        AtomicBoolean refundSawInterrupted = new AtomicBoolean(true);
        when(client.isConfigured()).thenReturn(true);
        when(quotaService.reserveUserQuota(userId)).thenReturn(reservation);
        when(client.completeJson(anyString(), anyString())).thenThrow(new IllegalStateException("boom"));
        doAnswer(invocation -> {
                    refundSawInterrupted.set(Thread.currentThread().isInterrupted());
                    return null;
                })
                .when(quotaService)
                .refundUserQuota(reservation);

        Thread.currentThread().interrupt();
        try {
            assertThrows(
                    IllegalStateException.class,
                    () -> service.publishAssist(userId, new AiPublishAssistReq("标题", "正文", List.of())));
            assertFalse(refundSawInterrupted.get());
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
        verify(quotaService).refundUserQuota(reservation);
    }

    @Test
    void publishAssist_doesNotRefundWhenQuotaReservationIsRejected() {
        OpenAiSdkClient client = mock(OpenAiSdkClient.class);
        AiQuotaService quotaService = mock(AiQuotaService.class);
        PostAiContentQuery postQuery = mock(PostAiContentQuery.class);
        CommentAiContentQuery commentQuery = mock(CommentAiContentQuery.class);
        AiAssistService service = new AiAssistService(client, quotaService, postQuery, commentQuery, cleanGuard());

        UUID userId = UUID.randomUUID();
        when(client.isConfigured()).thenReturn(true);
        when(quotaService.reserveUserQuota(userId)).thenThrow(new BusinessException(ErrorCode.AI_QUOTA_EXCEEDED));

        BusinessException ex = assertThrows(
                BusinessException.class,
                () -> service.publishAssist(userId, new AiPublishAssistReq("标题", "正文", List.of())));
        assertEquals(ErrorCode.AI_QUOTA_EXCEEDED, ex.getErrorCode());
        verify(client, never()).completeJson(anyString(), anyString());
        verify(quotaService, never()).refundUserQuota(any());
    }

    @Test
    void summarizePost_checksVisibilityBeforeConsumingQuotaOrCallingLlm() {
        OpenAiSdkClient client = mock(OpenAiSdkClient.class);
        AiQuotaService quotaService = mock(AiQuotaService.class);
        PostAiContentQuery postQuery = mock(PostAiContentQuery.class);
        CommentAiContentQuery commentQuery = mock(CommentAiContentQuery.class);
        AiAssistService service = new AiAssistService(client, quotaService, postQuery, commentQuery, cleanGuard());

        UUID viewerId = UUID.randomUUID();
        UUID postId = UUID.randomUUID();
        when(postQuery.getVisibleContent(viewerId, postId)).thenThrow(new BusinessException(ErrorCode.POST_NOT_FOUND));

        BusinessException ex = assertThrows(BusinessException.class, () -> service.summarizePost(viewerId, postId));
        assertEquals(ErrorCode.POST_NOT_FOUND, ex.getErrorCode());
        verify(quotaService, never()).reserveUserQuota(any());
        verify(quotaService, never()).refundUserQuota(any());
        verify(commentQuery, never()).listVisibleCommentContents(any(), any(), anyInt());
        verify(client, never()).completeJson(anyString(), anyString());
    }

    @Test
    void summarizePost_whenNoVisibleComments_returnsDefaultCommentSummary() throws Exception {
        OpenAiSdkClient client = mock(OpenAiSdkClient.class);
        AiQuotaService quotaService = mock(AiQuotaService.class);
        PostAiContentQuery postQuery = mock(PostAiContentQuery.class);
        CommentAiContentQuery commentQuery = mock(CommentAiContentQuery.class);
        AiAssistService service = new AiAssistService(client, quotaService, postQuery, commentQuery, cleanGuard());

        UUID viewerId = UUID.randomUUID();
        UUID postId = UUID.randomUUID();
        AiQuotaService.QuotaReservation reservation = reservation();
        when(postQuery.getVisibleContent(viewerId, postId)).thenReturn(new PostAiContent(postId, "栈桥散步", "记录傍晚海风与晚霞"));
        when(client.isConfigured()).thenReturn(true);
        when(quotaService.reserveUserQuota(viewerId)).thenReturn(reservation);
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
        verify(quotaService).reserveUserQuota(viewerId);
        verify(quotaService, never()).refundUserQuota(any());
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
    void openAiSdkClient_extractsJsonFenceAnywhereIgnoringCaseAndCrlf() throws Exception {
        OpenAiSdkClient client = new OpenAiSdkClient(defaultProperties(""), objectMapper);
        try {
            String lower = "前散文示例 {} 如下：\r\n```json\r\n{\"postSummary\":\"海风\",\"commentSummary\":\"友好\"}\r\n```\r\n尾注";
            JsonNode lowerNode = client.parseJsonObject(lower);
            assertEquals("海风", lowerNode.path("postSummary").asText());
            assertEquals("友好", lowerNode.path("commentSummary").asText());

            String upper = "示例 {} 开始\r\n```JSON\r\n{\"postSummary\":\"日落\",\"commentSummary\":\"温暖\"}\r\n```";
            JsonNode upperNode = client.parseJsonObject(upper);
            assertEquals("日落", upperNode.path("postSummary").asText());

            String mixed = "思考 {}\n```Json\n{\"postSummary\":\"潮汐\",\"commentSummary\":\"安静\"}\n```";
            assertEquals("潮汐", client.parseJsonObject(mixed).path("postSummary").asText());

            String polishedJsonFence = "示例：```json\n{\"k\":1}\n```";
            String rawJson = objectMapper.writeValueAsString(
                    Map.of("suggestedTags", List.of("md"), "polishedContent", polishedJsonFence, "summary", "说明"));
            assertEquals(
                    polishedJsonFence,
                    client.parseJsonObject(rawJson).path("polishedContent").asText());

            String polishedJavaFence = "示例：```java\nint x = 1;\n```";
            String fencedJson = "```json\n"
                    + objectMapper.writeValueAsString(Map.of(
                            "suggestedTags",
                            List.of("java"),
                            "polishedContent",
                            polishedJavaFence,
                            "summary",
                            "Java 示例"))
                    + "\n```";
            JsonNode fencedNode = client.parseJsonObject(fencedJson);
            assertEquals(polishedJavaFence, fencedNode.path("polishedContent").asText());
            assertEquals("Java 示例", fencedNode.path("summary").asText());
        } finally {
            client.close();
        }
    }

    @Test
    void openAiSdkClient_restoresInterruptFlagOnlyForInterruptedExceptionCause() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            exchange.getRequestBody().readAllBytes();
            String body = wrapCompletion("{}");
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();

        ObjectMapper interruptingMapper = mock(ObjectMapper.class);
        when(interruptingMapper.readTree(anyString()))
                .thenThrow(new RuntimeException("wrapped", new InterruptedException("interrupted")))
                .thenThrow(new RuntimeException("wrapped", new InterruptedIOException("timeout")));
        OpenAiSdkClient client = new OpenAiSdkClient(defaultProperties(""), interruptingMapper);
        try {
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
            client.overrideForTest(baseUrl, "sk-unit-test", "deepseek-chat", Duration.ofSeconds(2));

            BusinessException interrupted =
                    assertThrows(BusinessException.class, () -> client.completeJson("系统提示", "用户内容"));
            assertEquals(ErrorCode.AI_SERVICE_UNAVAILABLE, interrupted.getErrorCode());
            assertTrue(Thread.currentThread().isInterrupted());
            assertTrue(Thread.interrupted());

            BusinessException ioInterrupted =
                    assertThrows(BusinessException.class, () -> client.completeJson("系统提示", "用户内容"));
            assertEquals(ErrorCode.AI_SERVICE_UNAVAILABLE, ioInterrupted.getErrorCode());
            assertFalse(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
            client.close();
            server.stop(0);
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
                body = wrapCompletion(
                        "前散文含 {} 示例\r\n```JSON\r\n{\"postSummary\":\"海风纪行\",\"commentSummary\":\"一致好评\"}\r\n```\r\n尾声");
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

            // 1. 正常返回并优先提取前散文之后的 JSON 代码围栏（大小写与 CRLF 兼容）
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

            // 4. 上游超时降级 503 且零自动重试；普通超时不得主动置位线程中断标志
            mode.set(3);
            hits.set(0);
            BusinessException timeoutEx =
                    assertThrows(BusinessException.class, () -> client.completeJson("系统提示", "用户内容"));
            assertEquals(ErrorCode.AI_SERVICE_UNAVAILABLE, timeoutEx.getErrorCode());
            assertEquals(1, hits.get());
            assertFalse(Thread.currentThread().isInterrupted());
        } finally {
            client.close();
            server.stop(0);
        }
    }

    private JsonNode validPublishResponse() throws Exception {
        return objectMapper.readTree("{\"suggestedTags\":[\"海风\"],\"polishedContent\":\"润色正文\",\"summary\":\"摘要\"}");
    }

    private static String capturedUserPrompt(OpenAiSdkClient client) {
        ArgumentCaptor<String> promptCaptor = ArgumentCaptor.forClass(String.class);
        verify(client).completeJson(anyString(), promptCaptor.capture());
        return promptCaptor.getValue();
    }

    private static SensitiveWordGuard cleanGuard() {
        return new SensitiveWordGuard(texts -> SensitiveCheckResult.clean());
    }

    private static AiQuotaService.QuotaReservation reservation() {
        return new AiQuotaService.QuotaReservation("landfall:ai:quota:user:2026-01-01:test", 29);
    }

    private static void assertNoUnpairedSurrogates(String value) {
        for (int i = 0; i < value.length(); i++) {
            char current = value.charAt(i);
            if (Character.isHighSurrogate(current)) {
                assertTrue(
                        i + 1 < value.length() && Character.isLowSurrogate(value.charAt(i + 1)),
                        "isolated high surrogate at index " + i);
                i++;
            } else {
                assertFalse(Character.isLowSurrogate(current), "isolated low surrogate at index " + i);
            }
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
        return AiProperties.defaultsWithApiKey(apiKey);
    }
}
