-- Landfall（见屿）Sprint-1 确定性演示种子 · 步骤 0：重置
--
-- 只删除本种子创建的固定 UUID 行（前缀 019ac1a0-5e00-7a00-8a00-），
-- 真实用户与真实作品不受影响，因此可以反复执行。
--
-- 用法：
--   psql "$DATABASE_URL" -v ON_ERROR_STOP=1 -f seed/00_reset.sql
--
-- 依赖：V001__auth_init_rbac.sql 已执行；user_follows 与作品相关表在包 2 合入后才会存在，
-- 缺失时本脚本只打印 NOTICE 并跳过，不中断。

DO $$
DECLARE
    seed_prefix CONSTANT text := '019ac1a0-5e00-7a00-8a00-%';
BEGIN
    IF to_regclass('public.post_tags') IS NOT NULL THEN
        DELETE FROM post_tags
        WHERE post_id::text LIKE seed_prefix
           OR tag_id::text LIKE seed_prefix;
        RAISE NOTICE 'reset post_tags';
    END IF;

    IF to_regclass('public.media_assets') IS NOT NULL THEN
        DELETE FROM media_assets
        WHERE id::text LIKE seed_prefix
           OR post_id::text LIKE seed_prefix
           OR uploader_id::text LIKE seed_prefix;
        RAISE NOTICE 'reset media_assets';
    END IF;

    IF to_regclass('public.posts') IS NOT NULL THEN
        DELETE FROM posts WHERE id::text LIKE seed_prefix;
        RAISE NOTICE 'reset posts';
    END IF;

    IF to_regclass('public.tags') IS NOT NULL THEN
        DELETE FROM tags WHERE id::text LIKE seed_prefix;
        RAISE NOTICE 'reset tags';
    END IF;

    IF to_regclass('public.user_follows') IS NOT NULL THEN
        DELETE FROM user_follows
        WHERE follower_id::text LIKE seed_prefix
           OR followee_id::text LIKE seed_prefix;
        RAISE NOTICE 'reset user_follows';
    END IF;

    IF to_regclass('public.user_activity_logs') IS NOT NULL THEN
        DELETE FROM user_activity_logs
        WHERE id::text LIKE seed_prefix
           OR user_id::text LIKE seed_prefix;
        RAISE NOTICE 'reset user_activity_logs';
    END IF;

    IF to_regclass('public.sys_user_role') IS NOT NULL THEN
        DELETE FROM sys_user_role
        WHERE id::text LIKE seed_prefix
           OR user_id::text LIKE seed_prefix;
        RAISE NOTICE 'reset sys_user_role';
    END IF;

    DELETE FROM sys_user WHERE id::text LIKE seed_prefix;
    RAISE NOTICE 'reset sys_user';
END
$$;
