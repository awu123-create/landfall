package com.landfall.module.ai.internal;

import com.fasterxml.jackson.databind.JsonNode;
import com.landfall.module.ai.AiProperties;
import com.landfall.module.interaction.CommentAiSupport;
import com.landfall.module.interaction.CommentAuditCandidate;
import com.landfall.module.interaction.CommentAuditTransition;
import com.landfall.module.post.PostAiSupport;
import com.landfall.module.post.PostAuditCandidate;
import com.landfall.module.post.PostAuditTransition;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 异步 AI 语义合规复查与超时/异常人工兜底补偿服务（6 态审核流转核心引擎）。
 *
 * <p>仅使用系统独立 AI 配额，与个人交互配额严格隔离；当未配置大模型、系统配额耗尽、
 * 请求超时或 AI 裁决存疑时，均平滑转入 {@code MANUAL_REVIEW}，绝不阻塞发帖或评论主链路，
 * 且自动下架只置 {@code status = TAKEDOWN}，绝不覆盖作品原有 {@code visibility}。
 */
@Service
class AiComplianceAuditService {

    private static final Logger log = LoggerFactory.getLogger(AiComplianceAuditService.class);

    private static final String COMPLIANCE_SYSTEM_PROMPT =
            """
            你是多媒体社区「见屿 Landfall」的内容安全合规审核员。请审核用户发布的作品或评论是否存在涉政暴恐、违法违规、色情低俗、诈骗引流或恶意人身攻击。
            请严格输出一个合法的 JSON 对象，不要输出任何额外说明或 Markdown 标记：
            {
              "decision": "PASS | REVIEW | REJECT",
              "reason": "简短中文判定理由（不超过 120 字）"
            }
            判定规则：
            - PASS：内容健康合法、日常分享或正常交流。
            - REVIEW：语义模糊、疑似引流广告或需要人工上下文判断。
            - REJECT：明确违法违规、色情暴力、诈骗或严重辱骂攻击。
            """;

    private final OpenAiCompatibleClient openAiClient;
    private final AiQuotaService aiQuotaService;
    private final PostAiSupport postAiSupport;
    private final CommentAiSupport commentAiSupport;
    private final AuditRecordMapper auditRecordMapper;
    private final TransactionTemplate transactionTemplate;
    private final AiProperties aiProperties;
    private final Clock clock;

    @Autowired
    AiComplianceAuditService(
            OpenAiCompatibleClient openAiClient,
            AiQuotaService aiQuotaService,
            PostAiSupport postAiSupport,
            CommentAiSupport commentAiSupport,
            AuditRecordMapper auditRecordMapper,
            TransactionTemplate transactionTemplate,
            AiProperties aiProperties) {
        this(
                openAiClient,
                aiQuotaService,
                postAiSupport,
                commentAiSupport,
                auditRecordMapper,
                transactionTemplate,
                aiProperties,
                Clock.systemUTC());
    }

    AiComplianceAuditService(
            OpenAiCompatibleClient openAiClient,
            AiQuotaService aiQuotaService,
            PostAiSupport postAiSupport,
            CommentAiSupport commentAiSupport,
            AuditRecordMapper auditRecordMapper,
            TransactionTemplate transactionTemplate,
            AiProperties aiProperties,
            Clock clock) {
        this.openAiClient = Objects.requireNonNull(openAiClient, "openAiClient must not be null");
        this.aiQuotaService = Objects.requireNonNull(aiQuotaService, "aiQuotaService must not be null");
        this.postAiSupport = Objects.requireNonNull(postAiSupport, "postAiSupport must not be null");
        this.commentAiSupport = Objects.requireNonNull(commentAiSupport, "commentAiSupport must not be null");
        this.auditRecordMapper = Objects.requireNonNull(auditRecordMapper, "auditRecordMapper must not be null");
        this.transactionTemplate = Objects.requireNonNull(transactionTemplate, "transactionTemplate must not be null");
        this.aiProperties = Objects.requireNonNull(aiProperties, "aiProperties must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    void auditPost(UUID postId) {
        Optional<PostAuditCandidate> candidateOpt = postAiSupport.loadForAsyncAudit(postId);
        if (candidateOpt.isEmpty()) {
            return;
        }
        PostAuditCandidate candidate = candidateOpt.get();
        String tags = candidate.tagNames().isEmpty() ? "无" : String.join(", ", candidate.tagNames());
        String content = candidate.content() == null ? "" : candidate.content();
        String prompt =
                """
                待审对象：作品
                标题：%s
                标签：%s
                正文：%s
                """
                        .formatted(candidate.title(), tags, content);

        ComplianceVerdict verdict = evaluateContent(prompt);
        transactionTemplate.executeWithoutResult(status -> {
            Optional<PostAuditTransition> applied = postAiSupport.applyAiAuditDecision(
                    candidate.postId(), candidate.updatedAt(), verdict.toAuditStatus(), verdict.takedown());
            if (applied.isEmpty()) {
                return;
            }
            PostAuditTransition tr = applied.get();
            auditRecordMapper.insert(AuditRecordEntity.create(
                    "POST",
                    candidate.postId(),
                    "AI",
                    verdict.action(),
                    tr.fromAuditStatus(),
                    tr.toAuditStatus(),
                    tr.fromStatus(),
                    tr.toStatus(),
                    verdict.reason(),
                    null,
                    verdict.modelName()));
        });
    }

    void auditComment(UUID commentId) {
        Optional<CommentAuditCandidate> candidateOpt = commentAiSupport.loadForAsyncAudit(commentId);
        if (candidateOpt.isEmpty()) {
            return;
        }
        CommentAuditCandidate candidate = candidateOpt.get();
        String prompt =
                """
                待审对象：评论
                正文：%s
                """.formatted(candidate.content());

        ComplianceVerdict verdict = evaluateContent(prompt);
        transactionTemplate.executeWithoutResult(status -> {
            Optional<CommentAuditTransition> applied = commentAiSupport.applyAiAuditDecision(
                    candidate.commentId(), verdict.toAuditStatus(), verdict.takedown());
            if (applied.isEmpty()) {
                return;
            }
            CommentAuditTransition tr = applied.get();
            auditRecordMapper.insert(AuditRecordEntity.create(
                    "COMMENT",
                    candidate.commentId(),
                    "AI",
                    verdict.action(),
                    tr.fromAuditStatus(),
                    tr.toAuditStatus(),
                    tr.fromStatus(),
                    tr.toStatus(),
                    verdict.reason(),
                    null,
                    verdict.modelName()));
        });
    }

    int compensatePendingAudits() {
        Instant cutoff = Instant.now(clock).minusSeconds(aiProperties.auditCompensationStaleSeconds());
        int batchSize = aiProperties.auditCompensationBatchSize();
        int processed = 0;

        List<UUID> pendingPosts = postAiSupport.findPendingAiPostIds(cutoff, batchSize);
        for (UUID postId : pendingPosts) {
            try {
                auditPost(postId);
                processed++;
            } catch (RuntimeException ex) {
                log.warn("补偿审核作品失败 postId={}", postId, ex);
            }
        }

        List<UUID> pendingComments = commentAiSupport.findPendingAiCommentIds(cutoff, batchSize);
        for (UUID commentId : pendingComments) {
            try {
                auditComment(commentId);
                processed++;
            } catch (RuntimeException ex) {
                log.warn("补偿审核评论失败 commentId={}", commentId, ex);
            }
        }
        return processed;
    }

    private ComplianceVerdict evaluateContent(String userPrompt) {
        if (!openAiClient.isAvailable()) {
            return ComplianceVerdict.degraded("大模型未启用或未配置密钥，自动转人工复审");
        }
        if (!aiQuotaService.tryConsumeSystemQuota()) {
            return ComplianceVerdict.degraded("系统今日 AI 审核额度已耗尽，自动转人工复审");
        }
        try {
            JsonNode json = openAiClient.completeJson(COMPLIANCE_SYSTEM_PROMPT, userPrompt);
            String decision = json.path("decision").asText("").strip().toUpperCase(Locale.ROOT);
            String reason = json.path("reason").asText("").strip();
            String model = openAiClient.currentModel();
            return switch (decision) {
                case "PASS" -> new ComplianceVerdict(
                        "AI_PASSED", false, "PASS", reason.isEmpty() ? "AI 语义复查通过" : reason, model);
                case "REJECT" -> new ComplianceVerdict(
                        "AI_REJECTED", true, "REJECT", reason.isEmpty() ? "AI 语义复查拦截违规内容" : reason, model);
                case "REVIEW" -> new ComplianceVerdict(
                        "MANUAL_REVIEW", false, "REVIEW", reason.isEmpty() ? "AI 语义复查建议人工复审" : reason, model);
                default -> new ComplianceVerdict("MANUAL_REVIEW", false, "DEGRADE", "AI 返回未知审核裁决，自动转人工复审", model);
            };
        } catch (OpenAiCompatibleClient.AiClientException ex) {
            return ComplianceVerdict.degraded("AI 合规复查异常或超时，自动转人工复审");
        }
    }

    private record ComplianceVerdict(
            String toAuditStatus, boolean takedown, String action, String reason, String modelName) {

        static ComplianceVerdict degraded(String reason) {
            return new ComplianceVerdict("MANUAL_REVIEW", false, "DEGRADE", reason, null);
        }
    }
}
