-- Landfall（见屿）Sprint-2 确定性演示种子 · 步骤 0：重置
--
-- 只删除本种子相关的数据，真实用户不受影响，因此可以反复执行。
-- 除固定 UUID 前缀（019ac1a0-5e00-7a00-8a00-）外，也会清理「由演示账号发布的作品」
-- （例如演示时通过发布页新建、UUID 为随机值的纯文本作品），否则删除演示账号会被
-- posts.author_id 外键挡住。
--
-- 用法：
--   psql "$DATABASE_URL" -v ON_ERROR_STOP=1 -f seed/00_reset.sql
--
-- 依赖：V001–V003 已执行；缺失的表只跳过并打印 NOTICE，不中断。
-- 注意：后续新增「引用 posts / sys_user 的表」（点赞、收藏、评论、评分、通知、举报等）
--       时，需要在同一 PR 里补充对应的清理语句，否则重置会被外键阻止。

DO $$
DECLARE
    seed_prefix CONSTANT text := '019ac1a0-5e00-7a00-8a00-%';
BEGIN
    -- 1) 作品-标签：种子作品的关联 + 演示账号作品的关联 + 指向种子标签的关联
    IF to_regclass('public.post_tags') IS NOT NULL AND to_regclass('public.posts') IS NOT NULL THEN
        DELETE FROM post_tags
        WHERE post_id IN (
                  SELECT id FROM posts
                  WHERE id::text LIKE seed_prefix OR author_id::text LIKE seed_prefix
              )
           OR tag_id::text LIKE seed_prefix;
        RAISE NOTICE 'reset post_tags';
    END IF;

    -- 1b) Sprint-2：互动、敏感词样本（表存在才清理；缺失表不会阻塞重置）
    IF to_regclass('public.post_likes') IS NOT NULL AND to_regclass('public.posts') IS NOT NULL THEN
        DELETE FROM post_likes
        WHERE user_id::text LIKE seed_prefix
           OR post_id IN (
                  SELECT id FROM posts
                  WHERE id::text LIKE seed_prefix OR author_id::text LIKE seed_prefix
              );
        RAISE NOTICE 'reset post_likes';
    END IF;

    IF to_regclass('public.post_collects') IS NOT NULL AND to_regclass('public.posts') IS NOT NULL THEN
        DELETE FROM post_collects
        WHERE user_id::text LIKE seed_prefix
           OR post_id IN (
                  SELECT id FROM posts
                  WHERE id::text LIKE seed_prefix OR author_id::text LIKE seed_prefix
              );
        RAISE NOTICE 'reset post_collects';
    END IF;

    IF to_regclass('public.post_ratings') IS NOT NULL AND to_regclass('public.posts') IS NOT NULL THEN
        BEGIN
            DELETE FROM post_ratings
            WHERE post_id IN (
                      SELECT id FROM posts
                      WHERE id::text LIKE seed_prefix OR author_id::text LIKE seed_prefix
                  )
               OR user_id::text LIKE seed_prefix;
            RAISE NOTICE 'reset post_ratings';
        EXCEPTION WHEN undefined_column THEN
            RAISE NOTICE 'skip post_ratings: 列名与预期不一致（等包 4 的评分表定稿后同步）';
        END;
    END IF;

    IF to_regclass('public.comments') IS NOT NULL AND to_regclass('public.posts') IS NOT NULL THEN
        BEGIN
            DELETE FROM comments
            WHERE post_id IN (
                      SELECT id FROM posts
                      WHERE id::text LIKE seed_prefix OR author_id::text LIKE seed_prefix
                  )
               OR user_id::text LIKE seed_prefix;
            RAISE NOTICE 'reset comments';
        EXCEPTION WHEN undefined_column THEN
            RAISE NOTICE 'skip comments: 列名与预期不一致（等包 4 的评论表定稿后同步）';
        END;
    END IF;

    IF to_regclass('public.sensitive_words') IS NOT NULL THEN
        DELETE FROM sensitive_words WHERE id::text LIKE seed_prefix;
        RAISE NOTICE 'reset sensitive_words';
    END IF;

    -- 2) 媒体：种子上传的 + 演示账号上传的 + 挂在演示作品下的
    IF to_regclass('public.media_assets') IS NOT NULL THEN        IF to_regclass('public.posts') IS NOT NULL THEN
            DELETE FROM media_assets
            WHERE id::text LIKE seed_prefix
               OR uploader_id::text LIKE seed_prefix
               OR post_id IN (
                      SELECT id FROM posts
                      WHERE id::text LIKE seed_prefix OR author_id::text LIKE seed_prefix
                  );
        ELSE
            DELETE FROM media_assets
            WHERE id::text LIKE seed_prefix OR uploader_id::text LIKE seed_prefix;
        END IF;
        RAISE NOTICE 'reset media_assets';
    END IF;

    -- 3) 作品：种子 UUID 与演示账号发布的（含发布页新建的随机 UUID 作品）
    IF to_regclass('public.posts') IS NOT NULL THEN
        DELETE FROM posts
        WHERE id::text LIKE seed_prefix OR author_id::text LIKE seed_prefix;
        RAISE NOTICE 'reset posts';
    END IF;

    -- 4) 标签
    IF to_regclass('public.tags') IS NOT NULL THEN
        DELETE FROM tags WHERE id::text LIKE seed_prefix;
        RAISE NOTICE 'reset tags';
    END IF;

    -- 5) 关注关系
    IF to_regclass('public.user_follows') IS NOT NULL THEN
        DELETE FROM user_follows
        WHERE follower_id::text LIKE seed_prefix OR followee_id::text LIKE seed_prefix;
        RAISE NOTICE 'reset user_follows';
    END IF;

    -- 6) 活跃流水
    IF to_regclass('public.user_activity_logs') IS NOT NULL THEN
        DELETE FROM user_activity_logs
        WHERE id::text LIKE seed_prefix OR user_id::text LIKE seed_prefix;
        RAISE NOTICE 'reset user_activity_logs';
    END IF;

    -- 7) 角色绑定与账号
    IF to_regclass('public.sys_user_role') IS NOT NULL THEN
        DELETE FROM sys_user_role
        WHERE id::text LIKE seed_prefix OR user_id::text LIKE seed_prefix;
        RAISE NOTICE 'reset sys_user_role';
    END IF;

    DELETE FROM sys_user WHERE id::text LIKE seed_prefix;
    RAISE NOTICE 'reset sys_user';
END
$$;
