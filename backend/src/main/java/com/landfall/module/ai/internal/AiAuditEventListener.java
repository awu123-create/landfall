package com.landfall.module.ai.internal;

import com.landfall.module.ai.AiProperties;
import com.landfall.module.interaction.CommentAuditRequestedEvent;
import com.landfall.module.interaction.CommentShadowHiddenEvent;
import com.landfall.module.post.PostAuditRequestedEvent;
import com.landfall.module.post.PostTakedownEditedEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * 作品与评论审核事件监听器：
 *
 * <ul>
 *   <li>命中一般敏感词落 {@code SHADOW_HIDDEN} 或作者编辑已下架作品时，同步在原事务内写 {@code audit_records} 留痕；
 *   <li>正常发帖/发评提交事务后，异步触发大模型语义合规复查。
 * </ul>
 */
@Component
class AiAuditEventListener {

    private static final Logger log = LoggerFactory.getLogger(AiAuditEventListener.class);

    private final AiComplianceAuditService aiComplianceAuditService;
    private final AuditRecordMapper auditRecordMapper;
    private final AiProperties aiProperties;

    AiAuditEventListener(
            AiComplianceAuditService aiComplianceAuditService,
            AuditRecordMapper auditRecordMapper,
            AiProperties aiProperties) {
        this.aiComplianceAuditService = aiComplianceAuditService;
        this.auditRecordMapper = auditRecordMapper;
        this.aiProperties = aiProperties;
    }

    @EventListener
    @Transactional(propagation = Propagation.MANDATORY, rollbackFor = Exception.class)
    public void onCommentShadowHidden(CommentShadowHiddenEvent event) {
        String words = event.matchedWords() == null || event.matchedWords().isEmpty()
                ? ""
                : String.join("、", event.matchedWords());
        String reason = words.isEmpty() ? "命中一般敏感词，进入阿瓦隆影子隐藏待复审" : "命中一般敏感词（" + words + "），进入阿瓦隆影子隐藏待复审";
        auditRecordMapper.insert(AuditRecordEntity.create(
                "COMMENT",
                event.commentId(),
                "DFA",
                "REVIEW",
                null,
                "MANUAL_REVIEW",
                null,
                "SHADOW_HIDDEN",
                reason,
                null,
                null));
    }

    @EventListener
    @Transactional(propagation = Propagation.MANDATORY, rollbackFor = Exception.class)
    public void onPostTakedownEdited(PostTakedownEditedEvent event) {
        auditRecordMapper.insert(AuditRecordEntity.create(
                "POST",
                event.postId(),
                "SYSTEM",
                "REVIEW",
                event.fromAuditStatus(),
                "MANUAL_REVIEW",
                "TAKEDOWN",
                "TAKEDOWN",
                "作者编辑已下架作品，维持下架并转入人工复审",
                null,
                null));
    }

    @Async(AiConfig.AUDIT_EXECUTOR_BEAN)
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onPostAuditRequested(PostAuditRequestedEvent event) {
        if (!aiProperties.asyncAuditEnabled()) {
            return;
        }
        try {
            aiComplianceAuditService.auditPost(event.postId());
        } catch (RuntimeException ex) {
            log.warn("异步作品 AI 合规复查失败 postId={}", event.postId(), ex);
        }
    }

    @Async(AiConfig.AUDIT_EXECUTOR_BEAN)
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onCommentAuditRequested(CommentAuditRequestedEvent event) {
        if (!aiProperties.asyncAuditEnabled()) {
            return;
        }
        try {
            aiComplianceAuditService.auditComment(event.commentId());
        } catch (RuntimeException ex) {
            log.warn("异步评论 AI 合规复查失败 commentId={}", event.commentId(), ex);
        }
    }
}
