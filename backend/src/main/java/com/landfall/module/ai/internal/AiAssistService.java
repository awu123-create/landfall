package com.landfall.module.ai.internal;

import com.fasterxml.jackson.databind.JsonNode;
import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.module.interaction.CommentAiContentQuery;
import com.landfall.module.post.PostAiContent;
import com.landfall.module.post.PostAiContentQuery;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * 大模型交互式 AI 能力：发布页创作助手与详情页正文评论双总结。
 *
 * <p>零自有数据库表、摘要实时返回不落库；详情总结先经 {@link PostAiContentQuery} 校验可见性
 * （无权统一返 {@code 404 / 30001} 且不触碰配额或上游），再由 {@link CommentAiContentQuery}
 * 按当前访问者可见口径采样前 50 条评论。
 */
@Service
class AiAssistService {

    static final int MAX_TOTAL_INPUT_LENGTH = 12_000;
    static final int MAX_SUGGESTED_TAGS = 8;
    static final int MAX_TAG_LENGTH = 20;
    static final int SUMMARY_COMMENT_LIMIT = 50;
    static final String NO_VISIBLE_COMMENTS_SUMMARY = "暂无公开评论可供总结";

    private static final String PUBLISH_ASSIST_SYSTEM_PROMPT =
            """
            你是多媒体社区「见屿 Landfall」的中文创作助手。请严格输出一个合法的 JSON 对象，不要输出任何额外说明或 Markdown 标记。
            JSON 字段固定为：
            {
              "suggestedTags": ["标签1", "标签2"],
              "polishedContent": "润色后的正文",
              "summary": "一句话内容摘要"
            }
            要求：
            1. suggestedTags 最多 8 个简短中文或小写英文标签，不要带 # 号，单个不超过 20 字，尽量避免与已有标签重复。
            2. polishedContent 在保留原意的前提下优化表达与可读性。
            3. summary 为一句话精炼摘要。
            """;

    private static final String POST_SUMMARY_SYSTEM_PROMPT =
            """
            你是多媒体社区「见屿 Landfall」的内容总结助手。请严格基于给定作品正文与可见评论输出一个合法的 JSON 对象，不要编造未出现的事实，也不要输出任何额外说明或 Markdown 标记。
            JSON 字段固定为：
            {
              "postSummary": "100字以内的作品正文核心要点总结",
              "commentSummary": "100字以内的评论区主要观点与互动氛围总结"
            }
            """;

    private final OpenAiSdkClient openAiSdkClient;
    private final AiQuotaService aiQuotaService;
    private final PostAiContentQuery postAiContentQuery;
    private final CommentAiContentQuery commentAiContentQuery;

    AiAssistService(
            OpenAiSdkClient openAiSdkClient,
            AiQuotaService aiQuotaService,
            PostAiContentQuery postAiContentQuery,
            CommentAiContentQuery commentAiContentQuery) {
        this.openAiSdkClient = Objects.requireNonNull(openAiSdkClient, "openAiSdkClient must not be null");
        this.aiQuotaService = Objects.requireNonNull(aiQuotaService, "aiQuotaService must not be null");
        this.postAiContentQuery = Objects.requireNonNull(postAiContentQuery, "postAiContentQuery must not be null");
        this.commentAiContentQuery =
                Objects.requireNonNull(commentAiContentQuery, "commentAiContentQuery must not be null");
    }

    AiPublishAssistResp publishAssist(UUID userId, AiPublishAssistReq req) {
        Objects.requireNonNull(userId, "userId must not be null");
        Objects.requireNonNull(req, "req must not be null");

        String rawTitle = req.title() == null ? "" : req.title().strip();
        String rawContent = req.content() == null ? "" : req.content().strip();
        if (rawTitle.isEmpty() && rawContent.isEmpty()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "标题与正文至少填写一项");
        }

        String safeTitle = truncate(rawTitle, MAX_TOTAL_INPUT_LENGTH);
        String safeContent = truncate(rawContent, MAX_TOTAL_INPUT_LENGTH - safeTitle.length());

        if (!openAiSdkClient.isConfigured()) {
            throw new BusinessException(ErrorCode.AI_SERVICE_UNAVAILABLE);
        }

        aiQuotaService.consumeUserQuota(userId);
        String userPrompt = buildPublishAssistPrompt(safeTitle, safeContent, req.existingTags());
        JsonNode json = openAiSdkClient.completeJson(PUBLISH_ASSIST_SYSTEM_PROMPT, userPrompt);

        List<String> suggestedTags = extractSuggestedTags(json.path("suggestedTags"), req.existingTags());
        String polishedContent = requireNonBlankText(json.path("polishedContent"));
        String summary = requireNonBlankText(json.path("summary"));
        return new AiPublishAssistResp(suggestedTags, polishedContent, summary);
    }

    AiPostSummaryResp summarizePost(UUID viewerId, UUID postId) {
        Objects.requireNonNull(viewerId, "viewerId must not be null");
        Objects.requireNonNull(postId, "postId must not be null");

        // 第一步：严格前置可见性校验（无权或不存在一律抛 404/30001，零配额消耗、零上游调用）。
        PostAiContent post = postAiContentQuery.getVisibleContent(viewerId, postId);

        if (!openAiSdkClient.isConfigured()) {
            throw new BusinessException(ErrorCode.AI_SERVICE_UNAVAILABLE);
        }

        aiQuotaService.consumeUserQuota(viewerId);
        List<String> visibleComments =
                commentAiContentQuery.listVisibleCommentContents(viewerId, postId, SUMMARY_COMMENT_LIMIT);

        String userPrompt = buildSummaryPrompt(post, visibleComments);
        JsonNode json = openAiSdkClient.completeJson(POST_SUMMARY_SYSTEM_PROMPT, userPrompt);

        String postSummary = requireNonBlankText(json.path("postSummary"));
        String commentSummary = visibleComments.isEmpty()
                ? NO_VISIBLE_COMMENTS_SUMMARY
                : requireNonBlankText(json.path("commentSummary"));
        return new AiPostSummaryResp(postSummary, commentSummary);
    }

    private static String buildPublishAssistPrompt(String title, String content, List<String> existingTags) {
        String titlePart = title.isEmpty() ? "（未填写）" : title;
        String contentPart = content.isEmpty() ? "（未填写）" : content;
        String existingPart = existingTags == null || existingTags.isEmpty() ? "无" : String.join("、", existingTags);
        return """
                作品标题：%s
                作品正文：%s
                已有标签：%s
                """
                .formatted(titlePart, contentPart, existingPart);
    }

    private static String buildSummaryPrompt(PostAiContent post, List<String> visibleComments) {
        String safeTitle = truncate(post.title() == null ? "" : post.title().strip(), MAX_TOTAL_INPUT_LENGTH);
        String rawContent = post.content() == null ? "" : post.content().strip();
        String safeContent = truncate(rawContent, MAX_TOTAL_INPUT_LENGTH - safeTitle.length());
        String contentPart = safeContent.isEmpty() ? "（无正文，纯媒体作品）" : safeContent;

        StringBuilder commentsBlock = new StringBuilder();
        if (visibleComments.isEmpty()) {
            commentsBlock.append("暂无可见评论。");
        } else {
            int remaining = MAX_TOTAL_INPUT_LENGTH;
            for (int i = 0; i < visibleComments.size() && remaining > 0; i++) {
                String line = visibleComments.get(i) == null
                        ? ""
                        : visibleComments.get(i).strip();
                if (line.isEmpty()) {
                    continue;
                }
                String clipped = truncate(line, remaining);
                commentsBlock.append(i + 1).append(". ").append(clipped).append('\n');
                remaining -= clipped.length();
            }
            if (commentsBlock.isEmpty()) {
                commentsBlock.append("暂无可见评论。");
            }
        }
        return """
                作品标题：%s
                作品正文：
                %s

                可见评论（共 %d 条）：
                %s
                """
                .formatted(safeTitle, contentPart, visibleComments.size(), commentsBlock);
    }

    private static List<String> extractSuggestedTags(JsonNode node, List<String> existingTags) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return List.of();
        }
        if (!node.isArray()) {
            throw new BusinessException(ErrorCode.AI_SERVICE_UNAVAILABLE);
        }
        LinkedHashSet<String> existingNormalized = new LinkedHashSet<>();
        if (existingTags != null) {
            for (String tag : existingTags) {
                if (tag != null) {
                    String cleaned = normalizeTag(tag);
                    if (!cleaned.isEmpty()) {
                        existingNormalized.add(cleaned);
                    }
                }
            }
        }
        LinkedHashSet<String> result = new LinkedHashSet<>();
        for (JsonNode item : node) {
            if (!item.isTextual()) {
                continue;
            }
            String cleaned = normalizeTag(item.asText());
            if (cleaned.isEmpty() || cleaned.length() > MAX_TAG_LENGTH || existingNormalized.contains(cleaned)) {
                continue;
            }
            result.add(cleaned);
            if (result.size() >= MAX_SUGGESTED_TAGS) {
                break;
            }
        }
        return List.copyOf(result);
    }

    private static String normalizeTag(String raw) {
        return raw.strip().replaceFirst("^#+", "").strip().toLowerCase(Locale.ROOT);
    }

    private static String requireNonBlankText(JsonNode node) {
        if (node == null || !node.isTextual()) {
            throw new BusinessException(ErrorCode.AI_SERVICE_UNAVAILABLE);
        }
        String trimmed = node.asText().strip();
        if (trimmed.isEmpty()) {
            throw new BusinessException(ErrorCode.AI_SERVICE_UNAVAILABLE);
        }
        return trimmed;
    }

    private static String truncate(String value, int maxLength) {
        if (value == null || value.isEmpty() || maxLength <= 0) {
            return "";
        }
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }
}
