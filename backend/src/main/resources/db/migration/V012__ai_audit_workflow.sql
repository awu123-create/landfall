-- 包 7 大模型审核闭环：扩展 comments.audit_status（与 posts 共用 6 态审核状态机），新增 audit_records 留痕表。
-- 主键由应用层 UuidV7Generator.generate() 生成；时间列统一 TIMESTAMPTZ。

ALTER TABLE comments
    ADD COLUMN audit_status VARCHAR(24) NOT NULL DEFAULT 'PENDING_AI',
    ADD CONSTRAINT chk_comments_audit_status
        CHECK (audit_status IN (
            'PENDING_AI', 'AI_PASSED', 'MANUAL_REVIEW',
            'AI_REJECTED', 'MANUAL_PASSED', 'MANUAL_REJECTED'
        ));

-- 回填存量评论审核态：影子隐藏进人工复审队列，已下架标记人工驳回，正常评论视为已过审。
UPDATE comments
   SET audit_status = CASE
       WHEN status = 'SHADOW_HIDDEN' THEN 'MANUAL_REVIEW'
       WHEN status = 'TAKEDOWN' THEN 'MANUAL_REJECTED'
       ELSE 'AI_PASSED'
   END;

-- 待复审队列与 AI 定时补偿扫描索引（排除逻辑删除与私密作品）。
CREATE INDEX idx_posts_audit_status_created
    ON posts (audit_status, updated_at ASC, id ASC)
    WHERE status <> 'DELETED' AND visibility <> 'PRIVATE';

CREATE INDEX idx_comments_audit_status_created
    ON comments (audit_status, created_at ASC, id ASC)
    WHERE status <> 'DELETED';

CREATE TABLE audit_records (
    id UUID PRIMARY KEY,
    target_type VARCHAR(16) NOT NULL CHECK (target_type IN ('POST', 'COMMENT')),
    target_id UUID NOT NULL,
    decision_source VARCHAR(16) NOT NULL CHECK (decision_source IN ('DFA', 'AI', 'MANUAL', 'SYSTEM')),
    action VARCHAR(24) NOT NULL CHECK (action IN ('PASS', 'REVIEW', 'REJECT', 'DEGRADE')),
    from_audit_status VARCHAR(24),
    to_audit_status VARCHAR(24) NOT NULL CHECK (to_audit_status IN (
        'PENDING_AI', 'AI_PASSED', 'MANUAL_REVIEW',
        'AI_REJECTED', 'MANUAL_PASSED', 'MANUAL_REJECTED'
    )),
    from_content_status VARCHAR(24),
    to_content_status VARCHAR(24),
    reason VARCHAR(500) NOT NULL DEFAULT '',
    operator_id UUID REFERENCES sys_user (id) ON DELETE SET NULL,
    model_name VARCHAR(64),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_audit_records_target
    ON audit_records (target_type, target_id, created_at DESC, id DESC);

CREATE INDEX idx_audit_records_created
    ON audit_records (created_at DESC, id DESC);
