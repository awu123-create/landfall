-- Landfall（见屿）Sprint-2 确定性演示种子 · 步骤 5：敏感词样本
--
-- 依赖 V004__moderation_init_sensitive_words.sql（已合入 dev）。
-- 固定 UUID 号段 ...0c01–...0c03；词条必须归一化（btrim + lower）。
-- HIGH 词用于验证发帖拦截（错误码 30004），NORMAL 词用于后台词库展示。

DO $$
BEGIN
    IF to_regclass('public.sensitive_words') IS NULL THEN
        RAISE NOTICE 'deferred sensitive_words: 等待 V004 敏感词表合入';
        RETURN;
    END IF;

    INSERT INTO sensitive_words (id, word, level, category, enabled, created_at, updated_at)
    VALUES
        ('019ac1a0-5e00-7a00-8a00-000000000c01', '违禁词样本', 'HIGH', 'DEMO', true,
         now() - interval '1 day', now() - interval '1 day'),
        ('019ac1a0-5e00-7a00-8a00-000000000c02', '广告词样本', 'NORMAL', 'DEMO', true,
         now() - interval '1 day', now() - interval '1 day'),
        ('019ac1a0-5e00-7a00-8a00-000000000c03', '敏感样本', 'NORMAL', 'DEMO', true,
         now() - interval '1 day', now() - interval '1 day')
    ON CONFLICT DO NOTHING;
    RAISE NOTICE 'seed sensitive_words';
END
$$;
