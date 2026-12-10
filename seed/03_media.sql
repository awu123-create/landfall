-- Landfall（见屿）Sprint-1 确定性演示种子 · 步骤 3：图文作品的媒体素材
--
-- 14 条 media_assets（固定 UUID ...0601–060e），供 GET /api/v1/public/media/{assetId}/raw 读取。
-- raw_url 是「存储根目录」下的相对路径：默认 landfall.storage.local-path=./uploads，
-- 而后端由 `make backend-run` 在 backend/ 目录启动，因此图片需复制到 backend/uploads/images/。
--
-- 用法：
--   psql "$DATABASE_URL" -v ON_ERROR_STOP=1 -f seed/03_media.sql
--
-- 依赖：V003 的 media_assets 表（PR #44）。

DO $$
DECLARE
    missing text;
BEGIN
    IF to_regclass('public.media_assets') IS NULL THEN
        RAISE EXCEPTION '种子 03 无法执行：public.media_assets 不存在。请先合入包 2 的 V003__post_init_tables.sql（PR #44）。';
    END IF;

    SELECT string_agg(candidate, ', ' ORDER BY candidate)
      INTO missing
      FROM unnest(ARRAY[
               'id', 'uploader_id', 'post_id', 'media_type', 'raw_url', 'thumb_url',
               'cover_url', 'hls_url', 'play_mode', 'transcode_status', 'sort_order', 'metadata',
               'created_at', 'updated_at'
           ]) AS candidate
     WHERE NOT EXISTS (
               SELECT 1
                 FROM information_schema.columns c
                WHERE c.table_schema = 'public'
                  AND c.table_name = 'media_assets'
                  AND c.column_name = candidate
           );
    IF missing IS NOT NULL THEN
        RAISE EXCEPTION '种子 03 与当前 media_assets 表结构不一致，缺少列: %。请按 V003 的列清单调整 seed/03_media.sql。', missing;
    END IF;
END
$$;

INSERT INTO media_assets (
    id, uploader_id, post_id, media_type, raw_url, thumb_url, cover_url, hls_url,
    play_mode, transcode_status, metadata, created_at, updated_at
)
VALUES
    ('019ac1a0-5e00-7a00-8a00-000000000601',
     '019ac1a0-5e00-7a00-8a00-000000000101', '019ac1a0-5e00-7a00-8a00-000000000701',
     'IMAGE', '/images/post-01.jpg', NULL, NULL, NULL, 'IMAGE', 'READY',
     '{"mimeType":"image/jpeg","width":800,"height":1067}'::jsonb,
     now() - interval '2 hours', now() - interval '2 hours'),
    ('019ac1a0-5e00-7a00-8a00-000000000602',
     '019ac1a0-5e00-7a00-8a00-000000000101', '019ac1a0-5e00-7a00-8a00-000000000702',
     'IMAGE', '/images/post-02.jpg', NULL, NULL, NULL, 'IMAGE', 'READY',
     '{"mimeType":"image/jpeg","width":800,"height":1067}'::jsonb,
     now() - interval '5 hours', now() - interval '5 hours'),
    ('019ac1a0-5e00-7a00-8a00-000000000603',
     '019ac1a0-5e00-7a00-8a00-000000000101', '019ac1a0-5e00-7a00-8a00-000000000703',
     'IMAGE', '/images/post-03.jpg', NULL, NULL, NULL, 'IMAGE', 'READY',
     '{"mimeType":"image/jpeg","width":800,"height":600}'::jsonb,
     now() - interval '9 hours', now() - interval '9 hours'),
    ('019ac1a0-5e00-7a00-8a00-000000000604',
     '019ac1a0-5e00-7a00-8a00-000000000101', '019ac1a0-5e00-7a00-8a00-000000000705',
     'IMAGE', '/images/post-04.jpg', NULL, NULL, NULL, 'IMAGE', 'READY',
     '{"mimeType":"image/jpeg","width":800,"height":600}'::jsonb,
     now() - interval '20 hours', now() - interval '20 hours'),
    ('019ac1a0-5e00-7a00-8a00-000000000605',
     '019ac1a0-5e00-7a00-8a00-000000000101', '019ac1a0-5e00-7a00-8a00-000000000706',
     'IMAGE', '/images/post-05.jpg', NULL, NULL, NULL, 'IMAGE', 'READY',
     '{"mimeType":"image/jpeg","width":800,"height":1067}'::jsonb,
     now() - interval '26 hours', now() - interval '26 hours'),
    ('019ac1a0-5e00-7a00-8a00-000000000606',
     '019ac1a0-5e00-7a00-8a00-000000000101', '019ac1a0-5e00-7a00-8a00-000000000707',
     'IMAGE', '/images/post-06.jpg', NULL, NULL, NULL, 'IMAGE', 'READY',
     '{"mimeType":"image/jpeg","width":800,"height":1067}'::jsonb,
     now() - interval '31 hours', now() - interval '31 hours'),
    ('019ac1a0-5e00-7a00-8a00-000000000607',
     '019ac1a0-5e00-7a00-8a00-000000000101', '019ac1a0-5e00-7a00-8a00-000000000708',
     'IMAGE', '/images/post-07.jpg', NULL, NULL, NULL, 'IMAGE', 'READY',
     '{"mimeType":"image/jpeg","width":800,"height":600}'::jsonb,
     now() - interval '40 hours', now() - interval '40 hours'),
    ('019ac1a0-5e00-7a00-8a00-000000000608',
     '019ac1a0-5e00-7a00-8a00-000000000101', '019ac1a0-5e00-7a00-8a00-000000000709',
     'IMAGE', '/images/post-08.jpg', NULL, NULL, NULL, 'IMAGE', 'READY',
     '{"mimeType":"image/jpeg","width":800,"height":1067}'::jsonb,
     now() - interval '50 hours', now() - interval '50 hours'),
    ('019ac1a0-5e00-7a00-8a00-000000000609',
     '019ac1a0-5e00-7a00-8a00-000000000102', '019ac1a0-5e00-7a00-8a00-000000000710',
     'IMAGE', '/images/post-09.jpg', NULL, NULL, NULL, 'IMAGE', 'READY',
     '{"mimeType":"image/jpeg","width":800,"height":600}'::jsonb,
     now() - interval '58 hours', now() - interval '58 hours'),
    ('019ac1a0-5e00-7a00-8a00-00000000060a',
     '019ac1a0-5e00-7a00-8a00-000000000102', '019ac1a0-5e00-7a00-8a00-000000000711',
     'IMAGE', '/images/post-10.jpg', NULL, NULL, NULL, 'IMAGE', 'READY',
     '{"mimeType":"image/jpeg","width":800,"height":1067}'::jsonb,
     now() - interval '70 hours', now() - interval '70 hours'),
    ('019ac1a0-5e00-7a00-8a00-00000000060b',
     '019ac1a0-5e00-7a00-8a00-000000000102', '019ac1a0-5e00-7a00-8a00-000000000712',
     'IMAGE', '/images/post-11.jpg', NULL, NULL, NULL, 'IMAGE', 'READY',
     '{"mimeType":"image/jpeg","width":800,"height":600}'::jsonb,
     now() - interval '80 hours', now() - interval '80 hours'),
    ('019ac1a0-5e00-7a00-8a00-00000000060c',
     '019ac1a0-5e00-7a00-8a00-000000000102', '019ac1a0-5e00-7a00-8a00-000000000714',
     'IMAGE', '/images/post-12.jpg', NULL, NULL, NULL, 'IMAGE', 'READY',
     '{"mimeType":"image/jpeg","width":800,"height":1067}'::jsonb,
     now() - interval '110 hours', now() - interval '110 hours'),
    ('019ac1a0-5e00-7a00-8a00-00000000060d',
     '019ac1a0-5e00-7a00-8a00-000000000103', '019ac1a0-5e00-7a00-8a00-000000000716',
     'IMAGE', '/images/post-13.jpg', NULL, NULL, NULL, 'IMAGE', 'READY',
     '{"mimeType":"image/jpeg","width":800,"height":600}'::jsonb,
     now() - interval '150 hours', now() - interval '150 hours'),
    ('019ac1a0-5e00-7a00-8a00-00000000060e',
     '019ac1a0-5e00-7a00-8a00-000000000101', '019ac1a0-5e00-7a00-8a00-000000000717',
     'IMAGE', '/images/post-14.jpg', NULL, NULL, NULL, 'IMAGE', 'READY',
     '{"mimeType":"image/jpeg","width":800,"height":1067}'::jsonb,
     now() - interval '165 hours', now() - interval '165 hours'),
    -- Sprint-2：多图作品 719 的 3 张图；V005 后详情按 sort_order、created_at、id 排序。
    -- 顺序由文末 UPDATE 显式写成 0/1/2，created_at 仅作同序兜底。
    ('019ac1a0-5e00-7a00-8a00-00000000060f',
     '019ac1a0-5e00-7a00-8a00-000000000101', '019ac1a0-5e00-7a00-8a00-000000000719',
     'IMAGE', '/images/post-15.jpg', NULL, NULL, NULL, 'IMAGE', 'READY',
     '{"mimeType":"image/jpeg","width":800,"height":1067}'::jsonb,
     now() - interval '30 minutes', now() - interval '30 minutes'),
    ('019ac1a0-5e00-7a00-8a00-000000000610',
     '019ac1a0-5e00-7a00-8a00-000000000101', '019ac1a0-5e00-7a00-8a00-000000000719',
     'IMAGE', '/images/post-16.jpg', NULL, NULL, NULL, 'IMAGE', 'READY',
     '{"mimeType":"image/jpeg","width":800,"height":600}'::jsonb,
     now() - interval '30 minutes' + interval '1 second', now() - interval '30 minutes' + interval '1 second'),
    ('019ac1a0-5e00-7a00-8a00-000000000611',
     '019ac1a0-5e00-7a00-8a00-000000000101', '019ac1a0-5e00-7a00-8a00-000000000719',
     'IMAGE', '/images/post-17.jpg', NULL, NULL, NULL, 'IMAGE', 'READY',
     '{"mimeType":"image/jpeg","width":800,"height":1067}'::jsonb,
     now() - interval '30 minutes' + interval '2 seconds', now() - interval '30 minutes' + interval '2 seconds'),
    -- Sprint-2：短视频行。播放依赖包 2 的 Range 端点；端点未合入时详情只展示封面。
    ('019ac1a0-5e00-7a00-8a00-000000000612',
     '019ac1a0-5e00-7a00-8a00-000000000102', '019ac1a0-5e00-7a00-8a00-00000000071a',
     'VIDEO', '/videos/demo-01.mp4', NULL, '/images/post-18.jpg', NULL, 'RANGE', 'READY',
     '{"mimeType":"video/mp4","width":1280,"height":720,"durationSeconds":4}'::jsonb,
     now() - interval '45 minutes', now() - interval '45 minutes')
ON CONFLICT DO NOTHING;

-- V005：多图作品显式写展示顺序，避免同序时依赖数据库默认顺序。
UPDATE media_assets SET sort_order = 0 WHERE id = '019ac1a0-5e00-7a00-8a00-00000000060f';
UPDATE media_assets SET sort_order = 1 WHERE id = '019ac1a0-5e00-7a00-8a00-000000000610';
UPDATE media_assets SET sort_order = 2 WHERE id = '019ac1a0-5e00-7a00-8a00-000000000611';
