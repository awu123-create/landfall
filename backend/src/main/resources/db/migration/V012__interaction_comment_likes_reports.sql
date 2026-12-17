-- 评论点赞、最热排序与举报（不修改已合入的 V001~V011）。
-- 计数列冗余在 comments 上，与明细表同事务维护；删除评论级联删除明细。
ALTER TABLE comments
    ADD COLUMN like_count INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN report_count INTEGER NOT NULL DEFAULT 0,
    ADD CONSTRAINT chk_comments_like_count_non_negative CHECK (like_count >= 0),
    ADD CONSTRAINT chk_comments_report_count_non_negative CHECK (report_count >= 0);

-- 最热排序：同一作品下按点赞数倒序、时间倒序（与 PostCommentService 的 ORDER BY 对齐）。
CREATE INDEX idx_comments_post_like_count ON comments (post_id, like_count DESC, created_at DESC);

-- 后台「只看被举报」筛选：部分索引只覆盖被举报过的评论。
CREATE INDEX idx_comments_reported ON comments (report_count DESC, created_at DESC) WHERE report_count > 0;

CREATE TABLE comment_likes (
    id UUID PRIMARY KEY,
    comment_id UUID NOT NULL REFERENCES comments (id) ON DELETE CASCADE,
    user_id UUID NOT NULL REFERENCES sys_user (id) ON DELETE CASCADE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uk_comment_likes_comment_user UNIQUE (comment_id, user_id)
);

CREATE INDEX idx_comment_likes_user ON comment_likes (user_id, created_at DESC);

CREATE TABLE comment_reports (
    id UUID PRIMARY KEY,
    comment_id UUID NOT NULL REFERENCES comments (id) ON DELETE CASCADE,
    reporter_id UUID NOT NULL REFERENCES sys_user (id) ON DELETE CASCADE,
    reason VARCHAR(200) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uk_comment_reports_comment_reporter UNIQUE (comment_id, reporter_id),
    CONSTRAINT chk_comment_reports_reason CHECK (btrim(reason) <> '')
);

CREATE INDEX idx_comment_reports_comment ON comment_reports (comment_id, created_at DESC, id DESC);
CREATE INDEX idx_comment_reports_reporter ON comment_reports (reporter_id, created_at DESC);
