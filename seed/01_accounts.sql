-- Landfall（见屿）Sprint-1 确定性演示种子 · 步骤 1：演示账号
--
-- 3 个固定 UUID 的演示账号 + ROLE_USER 绑定 + 互相关注关系 + 活跃行为流水。
-- 登录口令统一为 Seed@12345，口令哈希由后端同版本 BCryptPasswordEncoder 生成后固化为字面量，
-- 因此无需在灌种子时再执行任何 Java 代码（仅供本地演示，禁止用于任何真实环境）。 -- pragma: allowlist secret
--
-- 用法：
--   psql "$DATABASE_URL" -v ON_ERROR_STOP=1 -f seed/01_accounts.sql
--
-- 幂等：所有 INSERT 均带 ON CONFLICT DO NOTHING；配合 seed/00_reset.sql 可反复重置。

INSERT INTO sys_user (id, username, email, password_hash, nickname, avatar_url, bio, status, created_at, updated_at)
VALUES
    ('019ac1a0-5e00-7a00-8a00-000000000101',
     'seed_yufeng',
     'yufeng@landfall.local',
     '$2a$10$0B0JSY4XsdpgdqrZqBUKx.zz3j6HY68HJavh/mJqCUj0oh4c5c.QK', -- pragma: allowlist secret
     '屿风',
     NULL,
     '喜欢拍照和咖啡，常在城市里乱走。',
     'NORMAL',
     now() - interval '6 days',
     now() - interval '6 days'),
    ('019ac1a0-5e00-7a00-8a00-000000000102',
     'seed_haiyan',
     'haiyan@landfall.local',
     '$2a$10$0B0JSY4XsdpgdqrZqBUKx.zz3j6HY68HJavh/mJqCUj0oh4c5c.QK', -- pragma: allowlist secret
     '海盐',
     NULL,
     '骑行、做饭、读书，周末尽量不看手机。',
     'NORMAL',
     now() - interval '3 days',
     now() - interval '3 days'),
    ('019ac1a0-5e00-7a00-8a00-000000000103',
     'seed_linjian',
     'linjian@landfall.local',
     '$2a$10$0B0JSY4XsdpgdqrZqBUKx.zz3j6HY68HJavh/mJqCUj0oh4c5c.QK', -- pragma: allowlist secret
     '林间',
     NULL,
     '露营和徒步爱好者，偶尔记录一些私人备忘。',
     'NORMAL',
     now() - interval '1 day',
     now() - interval '1 day'),
    -- Sprint-2：审核员账号用于验证后台敏感词/复审边界，不参与普通演示主链路。
    ('019ac1a0-5e00-7a00-8a00-000000000104',
     'seed_moderator',
     'moderator@landfall.local',
     '$2a$10$0B0JSY4XsdpgdqrZqBUKx.zz3j6HY68HJavh/mJqCUj0oh4c5c.QK', -- pragma: allowlist secret
     '审核员',
     NULL,
     '负责内容复审、敏感词治理与基础运维。',
     'NORMAL',
     now() - interval '8 hours',
     now() - interval '8 hours'),
    -- Sprint-2：冒烟专用账号；封禁、改密、资料编辑等破坏性用例只碰它，避免影响演示账号。
    ('019ac1a0-5e00-7a00-8a00-000000000105',
     'seed_smoke',
     'smoke@landfall.local',
     '$2a$10$0B0JSY4XsdpgdqrZqBUKx.zz3j6HY68HJavh/mJqCUj0oh4c5c.QK', -- pragma: allowlist secret
     '冒烟测试',
     NULL,
     '仅供自动化冒烟使用，请勿用于课堂演示。',
     'NORMAL',
     now() - interval '1 hour',
     now() - interval '1 hour')
ON CONFLICT DO NOTHING;

-- 绑定内置 ROLE_USER（UUID 来自 V001__auth_init_rbac.sql，已固定）。
INSERT INTO sys_user_role (id, user_id, role_id)
VALUES
    ('019ac1a0-5e00-7a00-8a00-000000000201',
     '019ac1a0-5e00-7a00-8a00-000000000101',
     '019ac0d6-d400-7000-8000-000000000001'),
    ('019ac1a0-5e00-7a00-8a00-000000000202',
     '019ac1a0-5e00-7a00-8a00-000000000102',
     '019ac0d6-d400-7000-8000-000000000001'),
    ('019ac1a0-5e00-7a00-8a00-000000000203',
     '019ac1a0-5e00-7a00-8a00-000000000103',
     '019ac0d6-d400-7000-8000-000000000001'),
    ('019ac1a0-5e00-7a00-8a00-000000000204',
     '019ac1a0-5e00-7a00-8a00-000000000104',
     '019ac0d6-d400-7000-8000-000000000002'),
    ('019ac1a0-5e00-7a00-8a00-000000000205',
     '019ac1a0-5e00-7a00-8a00-000000000105',
     '019ac0d6-d400-7000-8000-000000000001')
ON CONFLICT DO NOTHING;

-- 互相关注关系：屿风 <-> 海盐 为互关好友（用于演示 FRIENDS 可见性与「互相关注」按钮态），
-- 屿风 -> 林间 为单向关注。
INSERT INTO user_follows (id, follower_id, followee_id, created_at)
VALUES
    ('019ac1a0-5e00-7a00-8a00-000000000301',
     '019ac1a0-5e00-7a00-8a00-000000000101',
     '019ac1a0-5e00-7a00-8a00-000000000102',
     now() - interval '5 days'),
    ('019ac1a0-5e00-7a00-8a00-000000000302',
     '019ac1a0-5e00-7a00-8a00-000000000102',
     '019ac1a0-5e00-7a00-8a00-000000000101',
     now() - interval '5 days'),
    ('019ac1a0-5e00-7a00-8a00-000000000303',
     '019ac1a0-5e00-7a00-8a00-000000000101',
     '019ac1a0-5e00-7a00-8a00-000000000103',
     now() - interval '2 days')
ON CONFLICT DO NOTHING;

-- 活跃行为流水：给后台 DAU / 近 7 日趋势提供可见的基线数据（真实登录也会继续写入）。
INSERT INTO user_activity_logs (id, user_id, action_type, target_id, created_at)
VALUES
    ('019ac1a0-5e00-7a00-8a00-000000000801',
     '019ac1a0-5e00-7a00-8a00-000000000101',
     'LOGIN', NULL, now() - interval '2 hours'),
    ('019ac1a0-5e00-7a00-8a00-000000000802',
     '019ac1a0-5e00-7a00-8a00-000000000102',
     'LOGIN', NULL, now() - interval '4 hours'),
    ('019ac1a0-5e00-7a00-8a00-000000000803',
     '019ac1a0-5e00-7a00-8a00-000000000101',
     'LOGIN', NULL, now() - interval '1 day'),
    ('019ac1a0-5e00-7a00-8a00-000000000804',
     '019ac1a0-5e00-7a00-8a00-000000000103',
     'LOGIN', NULL, now() - interval '1 day'),
    ('019ac1a0-5e00-7a00-8a00-000000000805',
     '019ac1a0-5e00-7a00-8a00-000000000102',
     'LOGIN', NULL, now() - interval '2 days'),
    ('019ac1a0-5e00-7a00-8a00-000000000806',
     '019ac1a0-5e00-7a00-8a00-000000000101',
     'LOGIN', NULL, now() - interval '3 days'),
    ('019ac1a0-5e00-7a00-8a00-000000000807',
     '019ac1a0-5e00-7a00-8a00-000000000103',
     'LOGIN', NULL, now() - interval '4 days'),
    ('019ac1a0-5e00-7a00-8a00-000000000808',
     '019ac1a0-5e00-7a00-8a00-000000000102',
     'LOGIN', NULL, now() - interval '5 days'),
    ('019ac1a0-5e00-7a00-8a00-000000000809',
     '019ac1a0-5e00-7a00-8a00-000000000101',
     'LOGIN', NULL, now() - interval '6 days'),
    ('019ac1a0-5e00-7a00-8a00-00000000080a',
     '019ac1a0-5e00-7a00-8a00-000000000104',
     'LOGIN', NULL, now() - interval '8 hours'),
    ('019ac1a0-5e00-7a00-8a00-00000000080b',
     '019ac1a0-5e00-7a00-8a00-000000000105',
     'LOGIN', NULL, now() - interval '1 hour')
ON CONFLICT DO NOTHING;
