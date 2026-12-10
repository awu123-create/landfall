-- 作品内媒体展示顺序：先传后绑阶段由发布/编辑请求中的 assetIds 顺序写入 sort_order。
-- V003 已定义 media_assets，本次仅追加顺序列与其读取索引，不改动任何历史列。

ALTER TABLE media_assets ADD COLUMN sort_order SMALLINT NOT NULL DEFAULT 0;

ALTER TABLE media_assets
    ADD CONSTRAINT chk_media_assets_sort_order_non_negative CHECK (sort_order >= 0);

-- 作品详情按 (post_id, sort_order) 读取媒体；同序号时由 created_at、id 兜底排序，
-- 因此不建 UNIQUE(post_id, sort_order)，避免编辑换序时触发瞬间冲突。
DROP INDEX idx_media_assets_post_id;

CREATE INDEX idx_media_assets_post_order
    ON media_assets (post_id, sort_order) WHERE post_id IS NOT NULL;