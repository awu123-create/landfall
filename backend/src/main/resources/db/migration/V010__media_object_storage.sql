-- 媒体素材切换对象存储预签名直传直读：路径列正名为对象 Key，补充上传完成时间与绑定完成态强约束。
-- 历史迁移 V003 / V005 保持不可变，存量行 uploaded_at 回填为 created_at。

ALTER TABLE media_assets RENAME COLUMN raw_url TO object_key;
ALTER TABLE media_assets RENAME COLUMN thumb_url TO thumbnail_key;
ALTER TABLE media_assets RENAME COLUMN cover_url TO cover_key;
ALTER TABLE media_assets RENAME COLUMN hls_url TO hls_key;

ALTER TABLE media_assets
    RENAME CONSTRAINT chk_media_assets_raw_url_not_blank TO chk_media_assets_object_key_not_blank;
ALTER TABLE media_assets
    RENAME CONSTRAINT chk_media_assets_hls_url TO chk_media_assets_hls_key;

ALTER TABLE media_assets ADD COLUMN uploaded_at TIMESTAMPTZ;

UPDATE media_assets
   SET uploaded_at = created_at
 WHERE uploaded_at IS NULL;

ALTER TABLE media_assets
    ADD CONSTRAINT chk_media_assets_bound_uploaded
        CHECK (post_id IS NULL OR uploaded_at IS NOT NULL);
