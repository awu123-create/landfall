package com.landfall.module.moderation;

import java.util.List;
import java.util.Objects;

/**
 * 敏感词同步检测结果。未命中时 {@link #hit()} 为 {@code false} 且 {@link #highestLevel()} 为 {@code null}。
 */
public record SensitiveCheckResult(boolean hit, SensitiveWordLevel highestLevel, List<SensitiveWordMatch> matches) {

    private static final SensitiveCheckResult CLEAN = new SensitiveCheckResult(false, null, List.of());

    public SensitiveCheckResult {
        matches = List.copyOf(Objects.requireNonNull(matches, "matches must not be null"));
    }

    public static SensitiveCheckResult clean() {
        return CLEAN;
    }

    public static SensitiveCheckResult of(List<SensitiveWordMatch> matches) {
        Objects.requireNonNull(matches, "matches must not be null");
        if (matches.isEmpty()) {
            return CLEAN;
        }
        SensitiveWordLevel highest = matches.stream().anyMatch(match -> match.level() == SensitiveWordLevel.HIGH)
                ? SensitiveWordLevel.HIGH
                : SensitiveWordLevel.NORMAL;
        return new SensitiveCheckResult(true, highest, matches);
    }

    public List<String> matchedWords() {
        return matches.stream().map(SensitiveWordMatch::word).toList();
    }
}
