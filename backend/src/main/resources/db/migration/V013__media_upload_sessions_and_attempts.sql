-- 媒体双表模型升级（media_upload_sessions + media_assets）与转码世代租约列。
-- 历史迁移 V001 ~ V012 保持零改动；存量未完成意向行清理后移除 uploaded_at 可空列，确保 media_assets 仅存已核验正式素材。

CREATE TABLE media_upload_sessions (
    id UUID PRIMARY KEY,
    uploader_id UUID NOT NULL REFERENCES sys_user (id) ON DELETE CASCADE,
    target_asset_id UUID NOT NULL,
    media_type VARCHAR(16) NOT NULL,
    mime_type VARCHAR(64) NOT NULL,
    declared_size_bytes BIGINT NOT NULL,
    sha256 CHAR(64) NOT NULL,
    object_key VARCHAR(500) NOT NULL,
    derived_key VARCHAR(500),
    derived_size_bytes BIGINT,
    derived_sha256 CHAR(64),
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    committed_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT uk_media_upload_sessions_target_asset
        UNIQUE (target_asset_id),
    CONSTRAINT chk_media_upload_sessions_media_type
        CHECK (media_type IN ('IMAGE', 'VIDEO')),
    CONSTRAINT chk_media_upload_sessions_mime_type_not_blank
        CHECK (btrim(mime_type) <> ''),
    CONSTRAINT chk_media_upload_sessions_size_positive
        CHECK (declared_size_bytes > 0),
    CONSTRAINT chk_media_upload_sessions_sha256_hex
        CHECK (sha256 ~ '^[0-9a-f]{64}$'),
    CONSTRAINT chk_media_upload_sessions_object_key_not_blank
        CHECK (btrim(object_key) <> ''),
    CONSTRAINT chk_media_upload_sessions_derived_tuple
        CHECK (
            (derived_key IS NULL AND derived_size_bytes IS NULL AND derived_sha256 IS NULL)
            OR (
                derived_key IS NOT NULL
                AND btrim(derived_key) <> ''
                AND derived_size_bytes IS NOT NULL
                AND derived_size_bytes > 0
                AND derived_sha256 IS NOT NULL
                AND derived_sha256 ~ '^[0-9a-f]{64}$'
            )
        ),
    CONSTRAINT chk_media_upload_sessions_status
        CHECK (status IN ('PENDING', 'COMMITTED')),
    CONSTRAINT chk_media_upload_sessions_committed_at
        CHECK (
            (status = 'PENDING' AND committed_at IS NULL)
            OR (status = 'COMMITTED' AND committed_at IS NOT NULL)
        )
);

CREATE INDEX idx_media_upload_sessions_uploader
    ON media_upload_sessions (uploader_id);

CREATE INDEX idx_media_upload_sessions_pending_cleanup
    ON media_upload_sessions (created_at, id)
    WHERE status = 'PENDING';

-- 存量未完成意向行直接删除：其 object_key 指向的对象（客户端可能已直传成功）成为孤儿候选，
-- 本迁移不做对象存储 I/O，需运维人工或后续对账清理；删除方向符合「先删对象再删引用」的反面约束（此处只删引用）。
DELETE FROM media_assets
 WHERE uploaded_at IS NULL
   AND post_id IS NULL;

ALTER TABLE media_assets
    DROP CONSTRAINT chk_media_assets_bound_uploaded;

ALTER TABLE media_assets
    DROP COLUMN uploaded_at;

ALTER TABLE media_assets
    ADD COLUMN transcode_attempt INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN transcode_lease_until TIMESTAMPTZ;

UPDATE media_assets
   SET transcode_attempt = GREATEST((metadata ->> 'transcodeAttempts')::integer, 0)
 WHERE (metadata ->> 'transcodeAttempts') ~ '^[0-9]+$';

UPDATE media_assets
   SET transcode_lease_until = now()
 WHERE media_type = 'VIDEO'
   AND transcode_status = 'PROCESSING'
   AND transcode_lease_until IS NULL;

ALTER TABLE media_assets
    ADD CONSTRAINT chk_media_assets_transcode_attempt_non_negative
        CHECK (transcode_attempt >= 0);

CREATE INDEX idx_media_assets_transcode_queue
    ON media_assets (created_at, id)
    WHERE media_type = 'VIDEO'
      AND transcode_status IN ('FALLBACK_READY', 'PROCESSING');
