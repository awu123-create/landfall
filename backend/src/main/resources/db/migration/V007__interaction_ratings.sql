-- 作品评分：登录用户对同一作品限评一次、可改分；均分/人数在 posts 冗余列同事务刷新。
CREATE TABLE post_ratings (
    id UUID PRIMARY KEY,
    post_id UUID NOT NULL REFERENCES posts (id) ON DELETE CASCADE,
    user_id UUID NOT NULL REFERENCES sys_user (id) ON DELETE CASCADE,
    score SMALLINT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uk_post_ratings_post_user UNIQUE (post_id, user_id),
    CONSTRAINT chk_post_ratings_score CHECK (score BETWEEN 1 AND 5)
);

-- 详情页读均分/人数走 posts 冗余列；按 post 聚合与「我评过没有」走唯一索引前缀。
CREATE INDEX idx_post_ratings_post ON post_ratings (post_id);
