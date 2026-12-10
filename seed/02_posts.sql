-- Landfall（见屿）Sprint-1 确定性演示种子 · 步骤 2：标签与作品
--
-- 18 条固定 UUID 的演示作品（14 条图文 + 4 条纯文本，其中 1 条仅好友可见、1 条仅自己可见）
-- 与 8 个标签、24 条作品-标签关联。列结构对齐包 2 的 V003__post_init_tables.sql：
--   posts(id, author_id, title, content, post_type, visibility, status, audit_status, created_at, updated_at)
-- 图文作品的图片登记在 seed/03_media.sql 的 media_assets 中，由 GET /api/v1/public/media/{assetId}/raw 读取。
--
-- 用法：
--   psql "$DATABASE_URL" -v ON_ERROR_STOP=1 -f seed/02_posts.sql
--
-- 依赖：V003 作品表迁移已合入（PR #44）。表或列不匹配时本脚本直接报错并列出缺失项。

DO $$
DECLARE
    missing text;
BEGIN
    IF to_regclass('public.posts') IS NULL THEN
        RAISE EXCEPTION '种子 02 无法执行：public.posts 不存在。请先合入包 2 的 V003__post_init_tables.sql（PR #44）。';
    END IF;
    IF to_regclass('public.tags') IS NULL OR to_regclass('public.post_tags') IS NULL THEN
        RAISE EXCEPTION '种子 02 无法执行：tags 或 post_tags 不存在。请先合入包 2 的 V003__post_init_tables.sql。';
    END IF;

    SELECT string_agg(candidate, ', ' ORDER BY candidate)
      INTO missing
      FROM unnest(ARRAY[
               'id', 'author_id', 'title', 'content', 'post_type', 'visibility',
               'status', 'audit_status', 'created_at', 'updated_at'
           ]) AS candidate
     WHERE NOT EXISTS (
               SELECT 1
                 FROM information_schema.columns c
                WHERE c.table_schema = 'public'
                  AND c.table_name = 'posts'
                  AND c.column_name = candidate
           );
    IF missing IS NOT NULL THEN
        RAISE EXCEPTION '种子 02 与当前 posts 表结构不一致，缺少列: %。请按 V003 的列清单调整 seed/02_posts.sql。', missing;
    END IF;
END
$$;

-- 标签：名称遵循 GLOSSARY.md 的 Tag 归一化约定（去首尾空白、剥离前导 #、英文小写）。
-- V003 对 tags.name 有 CHECK (name = btrim(name) AND name = lower(name))，中文不受 lower 影响。
INSERT INTO tags (id, name)
VALUES
    ('019ac1a0-5e00-7a00-8a00-000000000401', '旅行'),
    ('019ac1a0-5e00-7a00-8a00-000000000402', '摄影'),
    ('019ac1a0-5e00-7a00-8a00-000000000403', '咖啡'),
    ('019ac1a0-5e00-7a00-8a00-000000000404', '手冲'),
    ('019ac1a0-5e00-7a00-8a00-000000000405', '城市漫游'),
    ('019ac1a0-5e00-7a00-8a00-000000000406', '读书'),
    ('019ac1a0-5e00-7a00-8a00-000000000407', '设计'),
    ('019ac1a0-5e00-7a00-8a00-000000000408', '周末计划'),
    ('019ac1a0-5e00-7a00-8a00-000000000409', '短片'),
    ('019ac1a0-5e00-7a00-8a00-00000000040a', '多图')
ON CONFLICT DO NOTHING;

-- 作品：时间为相对当前时间的固定偏移，保证「最新排序」与「近 7 日趋势」在演示当天都成立。
INSERT INTO posts (
    id, author_id, title, content, post_type, visibility, status, audit_status,
    created_at, updated_at
)
VALUES
    ('019ac1a0-5e00-7a00-8a00-000000000701',
     '019ac1a0-5e00-7a00-8a00-000000000101',
     '第一次去青岛，海风比想象中咸',
     '第一次去青岛，海风比想象中咸。栈桥边站了半小时，风把头发吹得乱七八糟，却很舒服。晚上在台东吃了烤鱿鱼。',
     'IMAGE', 'PUBLIC', 'PUBLISHED', 'AI_PASSED',
     now() - interval '2 hours', now() - interval '2 hours'),
    ('019ac1a0-5e00-7a00-8a00-000000000702',
     '019ac1a0-5e00-7a00-8a00-000000000101',
     '周末手冲咖啡记录：从磨豆到出杯',
     '周末在家试了新的手冲参数：15g 粉，240ml 水，92 度。前段花香很明显，尾段有点苦，下次把水温降一度。',
     'IMAGE', 'PUBLIC', 'PUBLISHED', 'AI_PASSED',
     now() - interval '5 hours', now() - interval '5 hours'),
    ('019ac1a0-5e00-7a00-8a00-000000000703',
     '019ac1a0-5e00-7a00-8a00-000000000101',
     '城市漫游：老城区的三个转角',
     '老城区的好处是可以随便走。今天绕了三个转角，遇到修表铺、旧书店和一只很凶的橘猫。',
     'IMAGE', 'PUBLIC', 'PUBLISHED', 'AI_PASSED',
     now() - interval '9 hours', now() - interval '9 hours'),
    ('019ac1a0-5e00-7a00-8a00-000000000704',
     '019ac1a0-5e00-7a00-8a00-000000000101',
     '关于「慢一点」这件事',
     '最近在想「慢一点」这件事。不是效率的反面，而是把注意力从下一件事收回来，放回手上这一件。',
     'TEXT', 'PUBLIC', 'PUBLISHED', 'AI_PASSED',
     now() - interval '13 hours', now() - interval '13 hours'),
    ('019ac1a0-5e00-7a00-8a00-000000000705',
     '019ac1a0-5e00-7a00-8a00-000000000101',
     '书架整理计划：把读过的书按颜色排',
     '把读过的书按书脊颜色重新排了一遍。找书变麻烦了，但每天看到那一排颜色会开心。',
     'IMAGE', 'PUBLIC', 'PUBLISHED', 'AI_PASSED',
     now() - interval '20 hours', now() - interval '20 hours'),
    ('019ac1a0-5e00-7a00-8a00-000000000706',
     '019ac1a0-5e00-7a00-8a00-000000000101',
     '周五晚上的电影清单',
     '周五晚上的电影清单：一部老片，一部动画，一部没看完的纪录片。零食是微波炉爆米花。',
     'IMAGE', 'PUBLIC', 'PUBLISHED', 'AI_PASSED',
     now() - interval '26 hours', now() - interval '26 hours'),
    ('019ac1a0-5e00-7a00-8a00-000000000707',
     '019ac1a0-5e00-7a00-8a00-000000000101',
     '拍到了一只很配合的猫',
     '在小区门口遇到一只很配合的猫。蹲下来它就自己凑过来，还换了个角度让我拍。',
     'IMAGE', 'PUBLIC', 'PUBLISHED', 'AI_PASSED',
     now() - interval '31 hours', now() - interval '31 hours'),
    ('019ac1a0-5e00-7a00-8a00-000000000708',
     '019ac1a0-5e00-7a00-8a00-000000000101',
     '雨天咖啡馆里的手写笔记',
     '下雨天不想回家，在咖啡馆写了两个小时笔记。写完发现全是废话，但心情好多了。',
     'IMAGE', 'PUBLIC', 'PUBLISHED', 'AI_PASSED',
     now() - interval '40 hours', now() - interval '40 hours'),
    ('019ac1a0-5e00-7a00-8a00-000000000709',
     '019ac1a0-5e00-7a00-8a00-000000000101',
     '我的桌面改造：从凌乱到顺手',
     '桌面改造完成：显示器抬高，线材收进桌下，只留键盘和一杯水。顺手程度提升明显。',
     'IMAGE', 'PUBLIC', 'PUBLISHED', 'AI_PASSED',
     now() - interval '50 hours', now() - interval '50 hours'),
    ('019ac1a0-5e00-7a00-8a00-000000000710',
     '019ac1a0-5e00-7a00-8a00-000000000102',
     '海边骑行 30 公里，风很大但很值',
     '海边骑行 30 公里，风很大但很值。中途在防波堤上休息，看了一会儿别人钓鱼。',
     'IMAGE', 'PUBLIC', 'PUBLISHED', 'AI_PASSED',
     now() - interval '58 hours', now() - interval '58 hours'),
    ('019ac1a0-5e00-7a00-8a00-000000000711',
     '019ac1a0-5e00-7a00-8a00-000000000102',
     '一人食：十五分钟的番茄意面',
     '一人食：十五分钟的番茄意面。番茄要炒到出沙，最后加一点煮面水收汁。',
     'IMAGE', 'PUBLIC', 'PUBLISHED', 'AI_PASSED',
     now() - interval '70 hours', now() - interval '70 hours'),
    ('019ac1a0-5e00-7a00-8a00-000000000712',
     '019ac1a0-5e00-7a00-8a00-000000000102',
     '这周读完的三本书',
     '这周读完的三本书，一本小说、一本随笔、一本讲设计的。随笔那本划了很多线。',
     'IMAGE', 'PUBLIC', 'PUBLISHED', 'AI_PASSED',
     now() - interval '80 hours', now() - interval '80 hours'),
    ('019ac1a0-5e00-7a00-8a00-000000000713',
     '019ac1a0-5e00-7a00-8a00-000000000102',
     '记录一次失败的登顶',
     '记录一次失败的登顶。走到三分之二开始下雨，路滑，果断下撤。遗憾但不后悔。',
     'TEXT', 'PUBLIC', 'PUBLISHED', 'AI_PASSED',
     now() - interval '96 hours', now() - interval '96 hours'),
    ('019ac1a0-5e00-7a00-8a00-000000000714',
     '019ac1a0-5e00-7a00-8a00-000000000102',
     '老相机拍出来的颗粒感',
     '用老相机拍了一卷，颗粒感很重。有些照片糊了，但糊得挺好看。',
     'IMAGE', 'PUBLIC', 'PUBLISHED', 'AI_PASSED',
     now() - interval '110 hours', now() - interval '110 hours'),
    ('019ac1a0-5e00-7a00-8a00-000000000715',
     '019ac1a0-5e00-7a00-8a00-000000000102',
     '给自己的工作日加一点仪式感',
     '给自己的工作日加一点仪式感：早上十分钟不看手机，只喝茶。坚持了一周，好像有点用。',
     'TEXT', 'PUBLIC', 'PUBLISHED', 'AI_PASSED',
     now() - interval '130 hours', now() - interval '130 hours'),
    ('019ac1a0-5e00-7a00-8a00-000000000716',
     '019ac1a0-5e00-7a00-8a00-000000000103',
     '周末露营：把帐篷搭在湖边',
     '周末露营：把帐篷搭在湖边。夜里风把外帐吹得哗哗响，但星星特别多。',
     'IMAGE', 'PUBLIC', 'PUBLISHED', 'AI_PASSED',
     now() - interval '150 hours', now() - interval '150 hours'),
    ('019ac1a0-5e00-7a00-8a00-000000000717',
     '019ac1a0-5e00-7a00-8a00-000000000101',
     '只有互关好友能看到的露营补给清单',
     '只有互关好友能看到的露营补给清单：气罐、头灯、折叠椅、防潮垫，还有两包泡面。',
     'IMAGE', 'FRIENDS', 'PUBLISHED', 'AI_PASSED',
     now() - interval '165 hours', now() - interval '165 hours'),
    ('019ac1a0-5e00-7a00-8a00-000000000718',
     '019ac1a0-5e00-7a00-8a00-000000000103',
     '私人备忘：明年想去的地方',
     '私人备忘：明年想去的地方。先记下来，能不能去再说。',
     'TEXT', 'PRIVATE', 'PUBLISHED', 'AI_PASSED',
     now() - interval '175 hours', now() - interval '175 hours'),
    -- Sprint-2：多图作品（3 张图，详情 media 数组按 created_at 排序）与短视频作品。
    ('019ac1a0-5e00-7a00-8a00-000000000719',
     '019ac1a0-5e00-7a00-8a00-000000000101',
     '周末露营的三张照片',
     '同一个周末的三张照片：湖边的第一张、帐篷和天幕、还有夜里亮起来的那盏灯。',
     'IMAGE', 'PUBLIC', 'PUBLISHED', 'AI_PASSED',
     now() - interval '30 minutes', now() - interval '30 minutes'),
    ('019ac1a0-5e00-7a00-8a00-00000000071a',
     '019ac1a0-5e00-7a00-8a00-000000000102',
     '短片：海边的日落',
     '用手机拍的一段海边日落，四秒钟，没有配乐。',
     'VIDEO', 'PUBLIC', 'PUBLISHED', 'AI_PASSED',
     now() - interval '45 minutes', now() - interval '45 minutes')
ON CONFLICT DO NOTHING;

-- 作品-标签关联（多对多）。V003 有 UNIQUE (post_id, tag_id)。
INSERT INTO post_tags (id, post_id, tag_id)
VALUES
    ('019ac1a0-5e00-7a00-8a00-000000000501', '019ac1a0-5e00-7a00-8a00-000000000701', '019ac1a0-5e00-7a00-8a00-000000000401'),
    ('019ac1a0-5e00-7a00-8a00-000000000502', '019ac1a0-5e00-7a00-8a00-000000000701', '019ac1a0-5e00-7a00-8a00-000000000402'),
    ('019ac1a0-5e00-7a00-8a00-000000000503', '019ac1a0-5e00-7a00-8a00-000000000702', '019ac1a0-5e00-7a00-8a00-000000000403'),
    ('019ac1a0-5e00-7a00-8a00-000000000504', '019ac1a0-5e00-7a00-8a00-000000000702', '019ac1a0-5e00-7a00-8a00-000000000404'),
    ('019ac1a0-5e00-7a00-8a00-000000000505', '019ac1a0-5e00-7a00-8a00-000000000703', '019ac1a0-5e00-7a00-8a00-000000000405'),
    ('019ac1a0-5e00-7a00-8a00-000000000506', '019ac1a0-5e00-7a00-8a00-000000000703', '019ac1a0-5e00-7a00-8a00-000000000402'),
    ('019ac1a0-5e00-7a00-8a00-000000000507', '019ac1a0-5e00-7a00-8a00-000000000704', '019ac1a0-5e00-7a00-8a00-000000000406'),
    ('019ac1a0-5e00-7a00-8a00-000000000508', '019ac1a0-5e00-7a00-8a00-000000000705', '019ac1a0-5e00-7a00-8a00-000000000406'),
    ('019ac1a0-5e00-7a00-8a00-000000000509', '019ac1a0-5e00-7a00-8a00-000000000705', '019ac1a0-5e00-7a00-8a00-000000000407'),
    ('019ac1a0-5e00-7a00-8a00-00000000050a', '019ac1a0-5e00-7a00-8a00-000000000706', '019ac1a0-5e00-7a00-8a00-000000000408'),
    ('019ac1a0-5e00-7a00-8a00-00000000050b', '019ac1a0-5e00-7a00-8a00-000000000707', '019ac1a0-5e00-7a00-8a00-000000000402'),
    ('019ac1a0-5e00-7a00-8a00-00000000050c', '019ac1a0-5e00-7a00-8a00-000000000708', '019ac1a0-5e00-7a00-8a00-000000000403'),
    ('019ac1a0-5e00-7a00-8a00-00000000050d', '019ac1a0-5e00-7a00-8a00-000000000709', '019ac1a0-5e00-7a00-8a00-000000000407'),
    ('019ac1a0-5e00-7a00-8a00-00000000050e', '019ac1a0-5e00-7a00-8a00-000000000710', '019ac1a0-5e00-7a00-8a00-000000000401'),
    ('019ac1a0-5e00-7a00-8a00-00000000050f', '019ac1a0-5e00-7a00-8a00-000000000710', '019ac1a0-5e00-7a00-8a00-000000000405'),
    ('019ac1a0-5e00-7a00-8a00-000000000510', '019ac1a0-5e00-7a00-8a00-000000000711', '019ac1a0-5e00-7a00-8a00-000000000408'),
    ('019ac1a0-5e00-7a00-8a00-000000000511', '019ac1a0-5e00-7a00-8a00-000000000712', '019ac1a0-5e00-7a00-8a00-000000000406'),
    ('019ac1a0-5e00-7a00-8a00-000000000512', '019ac1a0-5e00-7a00-8a00-000000000713', '019ac1a0-5e00-7a00-8a00-000000000401'),
    ('019ac1a0-5e00-7a00-8a00-000000000513', '019ac1a0-5e00-7a00-8a00-000000000714', '019ac1a0-5e00-7a00-8a00-000000000402'),
    ('019ac1a0-5e00-7a00-8a00-000000000514', '019ac1a0-5e00-7a00-8a00-000000000715', '019ac1a0-5e00-7a00-8a00-000000000408'),
    ('019ac1a0-5e00-7a00-8a00-000000000515', '019ac1a0-5e00-7a00-8a00-000000000716', '019ac1a0-5e00-7a00-8a00-000000000401'),
    ('019ac1a0-5e00-7a00-8a00-000000000516', '019ac1a0-5e00-7a00-8a00-000000000717', '019ac1a0-5e00-7a00-8a00-000000000401'),
    ('019ac1a0-5e00-7a00-8a00-000000000517', '019ac1a0-5e00-7a00-8a00-000000000717', '019ac1a0-5e00-7a00-8a00-000000000408'),
    ('019ac1a0-5e00-7a00-8a00-000000000518', '019ac1a0-5e00-7a00-8a00-000000000718', '019ac1a0-5e00-7a00-8a00-000000000401'),
    ('019ac1a0-5e00-7a00-8a00-000000000519', '019ac1a0-5e00-7a00-8a00-000000000719', '019ac1a0-5e00-7a00-8a00-000000000401'),
    ('019ac1a0-5e00-7a00-8a00-00000000051a', '019ac1a0-5e00-7a00-8a00-000000000719', '019ac1a0-5e00-7a00-8a00-00000000040a'),
    ('019ac1a0-5e00-7a00-8a00-00000000051b', '019ac1a0-5e00-7a00-8a00-00000000071a', '019ac1a0-5e00-7a00-8a00-000000000409'),
    ('019ac1a0-5e00-7a00-8a00-00000000051c', '019ac1a0-5e00-7a00-8a00-00000000071a', '019ac1a0-5e00-7a00-8a00-000000000401')
ON CONFLICT DO NOTHING;
