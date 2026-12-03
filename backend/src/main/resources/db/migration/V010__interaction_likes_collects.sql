-- 作品点赞与收藏：登录用户对同一作品的幂等互动关系。
-- 幂等由联合唯一约束 (post_id, user_id) 在库层兜底，并发重复点击不产生重复记录；
-- 计数实时 COUNT 查询，不在 posts 表冗余计数列（避免跨模块写他人表）。
-- 版本号取 V010：等包 2 的作品表迁移（V003）合入 dev 后再提 PR，避免与并行切片撞号。

CREATE TABLE post_likes (
    id UUID PRIMARY KEY,
    post_id UUID NOT NULL REFERENCES posts (id) ON DELETE CASCADE,
    user_id UUID NOT NULL REFERENCES sys_user (id) ON DELETE CASCADE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uk_post_likes_post_user UNIQUE (post_id, user_id)
);

-- 我的点赞列表与作品计数均按 (post_id, user_id) 命中联合唯一索引；
-- 反向按用户维度追加索引，供「我赞过的作品」时间倒序分页。
CREATE INDEX idx_post_likes_user ON post_likes (user_id, created_at DESC);

CREATE TABLE post_collects (
    id UUID PRIMARY KEY,
    post_id UUID NOT NULL REFERENCES posts (id) ON DELETE CASCADE,
    user_id UUID NOT NULL REFERENCES sys_user (id) ON DELETE CASCADE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uk_post_collects_post_user UNIQUE (post_id, user_id)
);

CREATE INDEX idx_post_collects_user ON post_collects (user_id, created_at DESC);
