-- 作品（Post）、标签（Tag）、作品-标签关联（PostTag）与媒体素材（MediaAsset）基线表。
-- 主键由应用层 UuidV7Generator.generate() 生成；时间列统一 TIMESTAMPTZ。
-- 媒体生命周期：先上传登记（post_id IS NULL = UNBOUND），发布作品时绑定（post_id 非空 = BOUND）。

CREATE TABLE posts (
    id UUID PRIMARY KEY,
    author_id UUID NOT NULL REFERENCES sys_user (id) ON DELETE RESTRICT,
    title VARCHAR(100) NOT NULL,
    content TEXT,
    post_type VARCHAR(16) NOT NULL,
    visibility VARCHAR(16) NOT NULL DEFAULT 'PUBLIC',
    status VARCHAR(16) NOT NULL DEFAULT 'PUBLISHED',
    audit_status VARCHAR(24) NOT NULL DEFAULT 'PENDING_AI',
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),

    like_count    INT NOT NULL DEFAULT 0,
    collect_count INT NOT NULL DEFAULT 0,
    comment_count INT NOT NULL DEFAULT 0,
    rating_sum    INT NOT NULL DEFAULT 0,
    rating_count  INT NOT NULL DEFAULT 0,
    rating_avg    NUMERIC(3,2) NOT NULL DEFAULT 0,

    CONSTRAINT chk_posts_title_not_blank
        CHECK (btrim(title) <> ''),
    CONSTRAINT chk_posts_post_type
        CHECK (post_type IN ('TEXT', 'IMAGE', 'VIDEO')),
    CONSTRAINT chk_posts_visibility
        CHECK (visibility IN ('PUBLIC', 'FRIENDS', 'PRIVATE')),
    CONSTRAINT chk_posts_status
        CHECK (status IN ('PUBLISHED', 'TAKEDOWN', 'DELETED')),
    CONSTRAINT chk_posts_audit_status
        CHECK (audit_status IN (
            'PENDING_AI', 'AI_PASSED', 'MANUAL_REVIEW',
            'AI_REJECTED', 'MANUAL_PASSED', 'MANUAL_REJECTED'
        )),

    CONSTRAINT chk_posts_text_content
        CHECK (post_type <> 'TEXT' OR (content IS NOT NULL AND btrim(content) <> '')),
    CONSTRAINT chk_posts_counts_non_negative
        CHECK (
            like_count >= 0 AND collect_count >= 0 AND comment_count >= 0
            AND rating_sum >= 0 AND rating_count >= 0
        ),
    CONSTRAINT chk_posts_rating_avg_range
        CHECK (rating_avg BETWEEN 0 AND 5)
);

-- 首页/个人主页按时间倒序；id 作为同毫秒的 tie-breaker
CREATE INDEX idx_posts_author_created_id
    ON posts (author_id, created_at DESC, id DESC);
CREATE INDEX idx_posts_created_id
    ON posts (created_at DESC, id DESC);
    -- 首页发现流复合索引（覆盖状态、可见性和排序）
CREATE INDEX idx_posts_feed
    ON posts (status, visibility, created_at DESC, id DESC);

CREATE TABLE tags (
    id UUID PRIMARY KEY,
    name VARCHAR(50) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),

    -- 标签必须先归一化：去首尾空白、去前导 #、英文转小写
    CONSTRAINT chk_tags_name_normalized
        CHECK (name = btrim(name) AND name = lower(name) AND name <> '')
);

CREATE UNIQUE INDEX uk_tags_name ON tags (name);

CREATE TABLE post_tags (
    id UUID PRIMARY KEY,
    post_id UUID NOT NULL REFERENCES posts (id) ON DELETE CASCADE,
    tag_id UUID NOT NULL REFERENCES tags (id) ON DELETE CASCADE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT uk_post_tags_post_tag UNIQUE (post_id, tag_id)
);

-- 按标签检索作品时走这条；唯一约束 (post_id, tag_id) 已覆盖 post_id 前缀
CREATE INDEX idx_post_tags_tag_id ON post_tags (tag_id);

CREATE TABLE media_assets (
    id UUID PRIMARY KEY,
    uploader_id UUID NOT NULL REFERENCES sys_user (id) ON DELETE RESTRICT,
    -- 先传后绑：NULL 表示 UNBOUND，非空表示已绑定作品
    post_id UUID REFERENCES posts (id) ON DELETE SET NULL,

    media_type VARCHAR(16) NOT NULL,

    -- 存储层相对路径（如 /images/<uuid>.jpg），不是浏览器直接访问的 URL
    raw_url VARCHAR(500) NOT NULL,
    -- 图片瀑布流缩略图；为空时读取方可回退 raw_url
    thumb_url VARCHAR(500),
    -- 视频封面（FFmpeg 抽帧）；图片可为空
    cover_url VARCHAR(500),
    -- HLS 播放列表路径；仅 play_mode='HLS' 时非空
    hls_url VARCHAR(500),

    play_mode VARCHAR(16) NOT NULL,
    transcode_status VARCHAR(24) NOT NULL,

    -- 约定：{"mimeType":"image/jpeg","sizeBytes":123456,"width":1080,"height":1440,"durationSeconds":null}
    metadata JSONB NOT NULL DEFAULT '{}'::jsonb,

    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT chk_media_assets_media_type
        CHECK (media_type IN ('IMAGE', 'VIDEO')),
    CONSTRAINT chk_media_assets_raw_url_not_blank
        CHECK (btrim(raw_url) <> ''),
    CONSTRAINT chk_media_assets_play_mode
        CHECK (play_mode IN ('IMAGE', 'RANGE', 'HLS')),
    CONSTRAINT chk_media_assets_transcode_status
        CHECK (transcode_status IN ('PROCESSING', 'READY', 'FALLBACK_READY', 'FAILED')),

    -- 图片只能 IMAGE；视频只能 RANGE / HLS
    CONSTRAINT chk_media_assets_play_mode_matches_type
        CHECK (
            (media_type = 'IMAGE' AND play_mode = 'IMAGE')
            OR (media_type = 'VIDEO' AND play_mode IN ('RANGE', 'HLS'))
        ),
    -- 图片没有转码过程，只能是 READY
    CONSTRAINT chk_media_assets_transcode_matches_type
        CHECK (
            (media_type = 'IMAGE' AND transcode_status = 'READY')
            OR media_type = 'VIDEO'
        ),
    -- HLS 必须有播放列表地址；非 HLS 不允许残留 hls_url
    CONSTRAINT chk_media_assets_hls_url
        CHECK (
            (play_mode = 'HLS' AND hls_url IS NOT NULL AND btrim(hls_url) <> '')
            OR (play_mode <> 'HLS' AND hls_url IS NULL)
        ),
    CONSTRAINT chk_media_assets_metadata_object
        CHECK (jsonb_typeof(metadata) = 'object')
);

-- 作品详情按 post_id 取媒体；只索引已绑定的行
CREATE INDEX idx_media_assets_post_id
    ON media_assets (post_id) WHERE post_id IS NOT NULL;
-- 孤儿素材清理 / 发布页“我还没绑定的素材”
CREATE INDEX idx_media_assets_unbound_uploader
    ON media_assets (uploader_id, created_at) WHERE post_id IS NULL;