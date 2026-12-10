-- 两级平铺评论：一级评论 root_id/parent_id 为真 NULL；回复统一挂 root_id，并用 parent_id + reply_to_user_id 标识回复对象。
CREATE TABLE comments (
    id UUID PRIMARY KEY,
    post_id UUID NOT NULL REFERENCES posts (id) ON DELETE CASCADE,
    user_id UUID NOT NULL REFERENCES sys_user (id) ON DELETE CASCADE,
    root_id UUID REFERENCES comments (id) ON DELETE CASCADE,
    parent_id UUID REFERENCES comments (id) ON DELETE CASCADE,
    reply_to_user_id UUID REFERENCES sys_user (id) ON DELETE SET NULL,
    content TEXT NOT NULL,
    status VARCHAR(24) NOT NULL DEFAULT 'NORMAL',
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT chk_comments_level CHECK (
        (root_id IS NULL AND parent_id IS NULL) OR root_id IS NOT NULL
    ),
    CONSTRAINT chk_comments_content CHECK (btrim(content) <> '')
);

-- 一级评论分页与「按 root 展开回复」共用这条复合索引。
CREATE INDEX idx_comments_post_root ON comments (post_id, root_id, created_at DESC, id DESC);
CREATE INDEX idx_comments_user ON comments (user_id, created_at DESC);
