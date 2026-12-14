package com.landfall.module.ai.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.module.interaction.CommentAiSupport;
import com.landfall.module.interaction.PublicCommentSnippet;
import com.landfall.module.post.PostAiSummarySource;
import com.landfall.module.post.PostAiSupport;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AiAssistServiceTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void publishAssist_normalizesAndDeduplicatesSuggestedTagsAgainstExisting() throws Exception {
        OpenAiCompatibleClient client = mock(OpenAiCompatibleClient.class);
        AiQuotaService quotaService = mock(AiQuotaService.class);
        PostAiSupport postAiSupport = mock(PostAiSupport.class);
        CommentAiSupport commentAiSupport = mock(CommentAiSupport.class);
        AiAssistService service = new AiAssistService(
                client,
                quotaService,
                postAiSupport,
                commentAiSupport,
                Clock.fixed(Instant.parse("2026-12-14T03:00:00Z"), ZoneOffset.UTC));

        UUID userId = UUID.randomUUID();
        when(client.isAvailable()).thenReturn(true);
        when(client.currentModel()).thenReturn("gpt-4o-mini");
        when(quotaService.consumeUserQuota(userId)).thenReturn(29);
        when(client.completeJson(anyString(), anyString()))
                .thenReturn(
                        objectMapper.readTree(
                                """
                        {
                          "suggestedTags": ["#Travel", "  JAVA ", "travel", "海风", "日落", "露营", "摄影", "多余标签"],
                          "polishedTitle": "海风与晚霞",
                          "polishedContent": "润色后的正文",
                          "summary": "一篇海边旅行记录"
                        }
                        """));

        AiPublishAssistResp resp = service.publishAssist(
                userId, new AiPublishAssistReq("海边笔记", "今天去海边吹风", List.of("#travel"), AiAssistMode.ALL));

        assertEquals(List.of("java", "海风", "日落", "露营", "摄影"), resp.suggestedTags());
        assertEquals("海风与晚霞", resp.polishedTitle());
        assertEquals("润色后的正文", resp.polishedContent());
        assertEquals("一篇海边旅行记录", resp.summary());
        assertEquals(29, resp.remainingDailyQuota());
    }

    @Test
    void publishAssist_refundsQuotaWhenUpstreamFails() {
        OpenAiCompatibleClient client = mock(OpenAiCompatibleClient.class);
        AiQuotaService quotaService = mock(AiQuotaService.class);
        PostAiSupport postAiSupport = mock(PostAiSupport.class);
        CommentAiSupport commentAiSupport = mock(CommentAiSupport.class);
        AiAssistService service = new AiAssistService(client, quotaService, postAiSupport, commentAiSupport);

        UUID userId = UUID.randomUUID();
        when(client.isAvailable()).thenReturn(true);
        when(quotaService.consumeUserQuota(userId)).thenReturn(9);
        when(client.completeJson(anyString(), anyString()))
                .thenThrow(new OpenAiCompatibleClient.AiClientException(
                        OpenAiCompatibleClient.AiClientException.Reason.UPSTREAM_FAILURE, "timeout"));

        BusinessException ex = assertThrows(
                BusinessException.class,
                () -> service.publishAssist(
                        userId, new AiPublishAssistReq("标题", "正文", List.of(), AiAssistMode.POLISH)));
        assertEquals(ErrorCode.AI_SERVICE_UNAVAILABLE, ex.getErrorCode());
        verify(quotaService).refundUserQuota(userId);
    }

    @Test
    void summarizePost_checksVisibilityBeforeConsumingQuotaOrCallingLlm() {
        OpenAiCompatibleClient client = mock(OpenAiCompatibleClient.class);
        AiQuotaService quotaService = mock(AiQuotaService.class);
        PostAiSupport postAiSupport = mock(PostAiSupport.class);
        CommentAiSupport commentAiSupport = mock(CommentAiSupport.class);
        AiAssistService service = new AiAssistService(client, quotaService, postAiSupport, commentAiSupport);

        UUID viewerId = UUID.randomUUID();
        UUID postId = UUID.randomUUID();
        when(postAiSupport.loadForSummary(viewerId, postId)).thenThrow(new BusinessException(ErrorCode.POST_NOT_FOUND));

        BusinessException ex = assertThrows(BusinessException.class, () -> service.summarizePost(viewerId, postId));
        assertEquals(ErrorCode.POST_NOT_FOUND, ex.getErrorCode());
        verify(quotaService, never()).consumeUserQuota(any());
        verify(client, never()).completeJson(anyString(), anyString());
    }

    @Test
    void summarizePost_usesOnlyPublicCommentsAndReturnsStructuredSummary() throws Exception {
        OpenAiCompatibleClient client = mock(OpenAiCompatibleClient.class);
        AiQuotaService quotaService = mock(AiQuotaService.class);
        PostAiSupport postAiSupport = mock(PostAiSupport.class);
        CommentAiSupport commentAiSupport = mock(CommentAiSupport.class);
        Instant now = Instant.parse("2026-12-14T03:00:00Z");
        AiAssistService service = new AiAssistService(
                client, quotaService, postAiSupport, commentAiSupport, Clock.fixed(now, ZoneOffset.UTC));

        UUID viewerId = UUID.randomUUID();
        UUID postId = UUID.randomUUID();
        when(postAiSupport.loadForSummary(viewerId, postId))
                .thenReturn(new PostAiSummarySource(postId, "栈桥吹风", "今天在青岛散步", "TEXT", List.of("旅行"), "屿风"));
        when(commentAiSupport.findPublicCommentsForSummary(any(), anyInt()))
                .thenReturn(List.of(new PublicCommentSnippet(UUID.randomUUID(), "海盐", "照片很有质感")));
        when(client.isAvailable()).thenReturn(true);
        when(client.currentModel()).thenReturn("gpt-4o-mini");
        when(quotaService.consumeUserQuota(viewerId)).thenReturn(28);
        when(client.completeJson(anyString(), anyString()))
                .thenReturn(
                        objectMapper.readTree(
                                """
                        {
                          "contentSummary": "记录青岛栈桥海风散步体验",
                          "commentSummary": "读者称赞照片质感",
                          "highlights": ["青岛栈桥", "海风散步"]
                        }
                        """));

        AiPostSummaryResp resp = service.summarizePost(viewerId, postId);
        assertEquals(postId, resp.postId());
        assertEquals("记录青岛栈桥海风散步体验", resp.contentSummary());
        assertEquals("读者称赞照片质感", resp.commentSummary());
        assertEquals(List.of("青岛栈桥", "海风散步"), resp.highlights());
        assertEquals(1, resp.analyzedCommentCount());
        assertEquals(28, resp.remainingDailyQuota());
        assertEquals(now, resp.generatedAt());
    }
}
