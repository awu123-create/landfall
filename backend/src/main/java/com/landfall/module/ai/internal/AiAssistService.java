package com.landfall.module.ai.internal;

import com.fasterxml.jackson.databind.JsonNode;
import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.module.interaction.CommentAiSupport;
import com.landfall.module.interaction.PublicCommentSnippet;
import com.landfall.module.post.PostAiSummarySource;
import com.landfall.module.post.PostAiSupport;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * 大模型交互式 AI 能力：发布页助手（推荐标签 / 润色正文 / 生成摘要）与详情页正文评论双总结。
 *
 * <p>严格校验可见性（详情总结先过 {@code PostAccessPolicy.canView}，未通过统一返 {@code 404 / 30001}）
 * 并隔离个人每日配额（{@code 429 / 60001}）；上游不可用或未配置密钥时返回 {@code 503 / 60002} 降级提示。
 */
@Service
class AiAssistService {

    private static final int MAX_SUGGESTED_TAGS = 5;
    private static final int MAX_TAG_LENGTH = 50;
    private static final int SUMMARY_COMMENT_SAMPLE_LIMIT = 30;

    private static final String PUBLISH_ASSIST_SYSTEM_PROMPT =
            """
            你是多媒体社区「见屿 Landfall」的中文创作助手。请严格输出一个合法的 JSON 对象，不要输出任何额外说明或 Markdown 标记。
            JSON 字段固定为：
            {
              "suggestedTags": ["标签1", "标签2"],
              "polishedTitle": "润色后的标题",
              "polishedContent": "润色后的正文",
              "summary": "一句话内容摘要"
            }
            要求：
            1. suggestedTags 最多 5 个简短中文或小写英文标签，不要带 # 号，尽量避开已选标签重复项。
            2. 若某字段无需修改，可返回合理建议或空字符串。
            """;

    private static final String POST_SUMMARY_SYSTEM_PROMPT =
            """
            你是多媒体社区「见屿 Landfall」的内容总结助手。请严格基于给定作品正文与公开评论输出一个合法 JSON 对象，不要编造未出现的事实，也不要输出 Markdown 标记。
            JSON 字段固定为：
            {
              "contentSummary": "80字以内的作品正文核心要点总结",
              "commentSummary": "80字以内的评论区观点与互动氛围总结（若无公开评论请明确说明暂无公开评论）",
              "highlights": ["要点1", "要点2"]
            }
            """;

    private final OpenAiCompatibleClient openAiClient;
    private final AiQuotaService aiQuotaService;
    private final PostAiSupport postAiSupport;
    private final CommentAiSupport commentAiSupport;
    private final Clock clock;

    @Autowired
    AiAssistService(
            OpenAiCompatibleClient openAiClient,
            AiQuotaService aiQuotaService,
            PostAiSupport postAiSupport,
            CommentAiSupport commentAiSupport) {
        this(openAiClient, aiQuotaService, postAiSupport, commentAiSupport, Clock.systemUTC());
    }

    AiAssistService(
            OpenAiCompatibleClient openAiClient,
            AiQuotaService aiQuotaService,
            PostAiSupport postAiSupport,
            CommentAiSupport commentAiSupport,
            Clock clock) {
        this.openAiClient = Objects.requireNonNull(openAiClient, "openAiClient must not be null");
        this.aiQuotaService = Objects.requireNonNull(aiQuotaService, "aiQuotaService must not be null");
        this.postAiSupport = Objects.requireNonNull(postAiSupport, "postAiSupport must not be null");
        this.commentAiSupport = Objects.requireNonNull(commentAiSupport, "commentAiSupport must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    AiQuotaResp getQuota(UUID userId) {
        return new AiQuotaResp(
                aiQuotaService.userDailyLimit(),
                aiQuotaService.remainingUserQuota(userId),
                aiQuotaService.currentQuotaDate());
    }

    AiPublishAssistResp publishAssist(UUID userId, AiPublishAssistReq req) {
        Objects.requireNonNull(userId, "userId must not be null");
        Objects.requireNonNull(req, "req must not be null");
        if (!openAiClient.isAvailable()) {
            throw new BusinessException(ErrorCode.AI_SERVICE_UNAVAILABLE);
        }

        AiAssistMode mode = req.mode() == null ? AiAssistMode.ALL : req.mode();
        int remainingQuota = aiQuotaService.consumeUserQuota(userId);
        try {
            String userPrompt = buildPublishAssistPrompt(req, mode);
            JsonNode json = openAiClient.completeJson(PUBLISH_ASSIST_SYSTEM_PROMPT, userPrompt);
            List<String> suggestedTags = extractSuggestedTags(json.path("suggestedTags"), req.existingTags());
            String polishedTitle = normalizeOptionalText(json.path("polishedTitle"));
            String polishedContent = normalizeOptionalText(json.path("polishedContent"));
            String summary = normalizeOptionalText(json.path("summary"));
            return new AiPublishAssistResp(
                    suggestedTags,
                    polishedTitle,
                    polishedContent,
                    summary,
                    openAiClient.currentModel(),
                    remainingQuota);
        } catch (OpenAiCompatibleClient.AiClientException ex) {
            aiQuotaService.refundUserQuota(userId);
            throw new BusinessException(ErrorCode.AI_SERVICE_UNAVAILABLE);
        }
    }

    AiPostSummaryResp summarizePost(UUID viewerId, UUID postId) {
        Objects.requireNonNull(viewerId, "viewerId must not be null");
        Objects.requireNonNull(postId, "postId must not be null");

        // 严格前置可见性校验：私密 / 非互关好友 / 下架 / 已删统一 404 / 30001，且不消耗用户配额。
        PostAiSummarySource post = postAiSupport.loadForSummary(viewerId, postId);
        List<PublicCommentSnippet> publicComments =
                commentAiSupport.findPublicCommentsForSummary(postId, SUMMARY_COMMENT_SAMPLE_LIMIT);

        if (!openAiClient.isAvailable()) {
            throw new BusinessException(ErrorCode.AI_SERVICE_UNAVAILABLE);
        }

        int remainingQuota = aiQuotaService.consumeUserQuota(viewerId);
        try {
            String userPrompt = buildSummaryPrompt(post, publicComments);
            JsonNode json = openAiClient.completeJson(POST_SUMMARY_SYSTEM_PROMPT, userPrompt);
            String contentSummary =
                    fallbackText(normalizeOptionalText(json.path("contentSummary")), "作品聚焦「" + post.title() + "」。");
            String commentSummary = fallbackText(
                    normalizeOptionalText(json.path("commentSummary")),
                    publicComments.isEmpty() ? "暂无公开评论可供总结。" : "评论区围绕作品内容展开交流。");
            List<String> highlights = extractHighlights(json.path("highlights"));
            return new AiPostSummaryResp(
                    postId,
                    contentSummary,
                    commentSummary,
                    highlights,
                    publicComments.size(),
                    openAiClient.currentModel(),
                    remainingQuota,
                    Instant.now(clock));
        } catch (OpenAiCompatibleClient.AiClientException ex) {
            aiQuotaService.refundUserQuota(viewerId);
            throw new BusinessException(ErrorCode.AI_SERVICE_UNAVAILABLE);
        }
    }

    private static String buildPublishAssistPrompt(AiPublishAssistReq req, AiAssistMode mode) {
        String existing = req.existingTags() == null || req.existingTags().isEmpty()
                ? "无"
                : String.join(", ", req.existingTags());
        String content = req.content() == null || req.content().isBlank()
                ? "(无正文)"
                : req.content().strip();
        return """
                助手模式：%s
                作品标题：%s
                作品正文：%s
                已有标签：%s
                """
                .formatted(mode.name(), req.title().strip(), content, existing);
    }

    private static String buildSummaryPrompt(PostAiSummarySource post, List<PublicCommentSnippet> publicComments) {
        String tags = post.tagNames().isEmpty() ? "无" : String.join(", ", post.tagNames());
        String content = post.content() == null || post.content().isBlank()
                ? "(无正文，纯媒体作品)"
                : post.content().strip();
        StringBuilder commentsBlock = new StringBuilder();
        if (publicComments.isEmpty()) {
            commentsBlock.append("暂无公开评论。");
        } else {
            for (int i = 0; i < publicComments.size(); i++) {
                PublicCommentSnippet item = publicComments.get(i);
                commentsBlock
                        .append(i + 1)
                        .append(". ")
                        .append(item.authorNickname())
                        .append("：")
                        .append(item.content())
                        .append('\n');
            }
        }
        return """
                作品标题：%s
                作者：%s
                内容形态：%s
                标签：%s
                正文：
                %s

                公开评论（共 %d 条）：
                %s
                """
                .formatted(
                        post.title(),
                        post.authorNickname(),
                        post.postType(),
                        tags,
                        content,
                        publicComments.size(),
                        commentsBlock);
    }

    private static List<String> extractSuggestedTags(JsonNode node, List<String> existingTags) {
        if (!node.isArray()) {
            return List.of();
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

    private static List<String> extractHighlights(JsonNode node) {
        if (!node.isArray()) {
            return List.of();
        }
        List<String> items = new ArrayList<>();
        for (JsonNode entry : node) {
            if (entry.isTextual() && !entry.asText().isBlank()) {
                items.add(entry.asText().strip());
                if (items.size() >= 4) {
                    break;
                }
            }
        }
        return List.copyOf(items);
    }

    private static String normalizeTag(String raw) {
        return raw.strip().replaceFirst("^#+", "").strip().toLowerCase(Locale.ROOT);
    }

    private static String normalizeOptionalText(JsonNode node) {
        if (!node.isTextual()) {
            return null;
        }
        String trimmed = node.asText().strip();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String fallbackText(String value, String fallback) {
        return value == null ? fallback : value;
    }
}
