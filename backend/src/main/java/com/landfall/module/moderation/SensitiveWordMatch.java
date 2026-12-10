package com.landfall.module.moderation;

import java.util.Objects;

/**
 * 单条命中的敏感词及其严重级别。
 */
public record SensitiveWordMatch(String word, SensitiveWordLevel level) {

    public SensitiveWordMatch {
        Objects.requireNonNull(word, "word must not be null");
        Objects.requireNonNull(level, "level must not be null");
    }
}
