-- 敏感词库表（支持 HIGH 高危拦截与 NORMAL 一般敏感词分级，配合 Redis 版本号驱动内存 DFA 热更新）。
-- 主键由应用层 UuidV7Generator.generate() 生成；时间列统一 TIMESTAMPTZ。

CREATE TABLE sensitive_words (
    id UUID PRIMARY KEY,
    word VARCHAR(64) NOT NULL,
    level VARCHAR(16) NOT NULL,
    category VARCHAR(32) NOT NULL DEFAULT 'GENERAL',
    enabled BOOLEAN NOT NULL DEFAULT true,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),

    -- 词条必须先去首尾空白并转小写归一化，防止大小写或空白差异绕过唯一约束与 DFA 匹配
    CONSTRAINT chk_sensitive_words_word_normalized
        CHECK (word = btrim(word) AND word = lower(word) AND word <> ''),
    CONSTRAINT chk_sensitive_words_level
        CHECK (level IN ('HIGH', 'NORMAL')),
    CONSTRAINT chk_sensitive_words_category_not_blank
        CHECK (btrim(category) <> '')
);

CREATE UNIQUE INDEX uk_sensitive_words_word
    ON sensitive_words (word);

CREATE INDEX idx_sensitive_words_enabled
    ON sensitive_words (enabled, level);
