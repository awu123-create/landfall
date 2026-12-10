-- 作品点赞与收藏：登录用户对同一作品的幂等互动关系。
-- 幂等由联合唯一约束 (post_id, user_id) 在库层兜底，并发重复点击不产生重复记录；
-- 评论与评分计数按 posts 冗余列同事务维护，见 PostInteractionService。
-- 版本号 V006：dev 当前最大为 V005（媒体排序），按「最大版本号 +1」顺延，避免与并行切片撞号。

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
