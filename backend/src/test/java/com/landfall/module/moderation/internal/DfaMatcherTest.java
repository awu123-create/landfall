package com.landfall.module.moderation.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.landfall.module.moderation.SensitiveCheckResult;
import com.landfall.module.moderation.SensitiveWordLevel;
import java.util.List;
import org.junit.jupiter.api.Test;

class DfaMatcherTest {

    @Test
    void match_detectsChineseAndCaseInsensitiveEnglishAcrossMultipleFields() {
        DfaMatcher matcher = DfaMatcher.compile(List.of(
                new DfaMatcher.WordEntry("违禁词", SensitiveWordLevel.HIGH),
                new DfaMatcher.WordEntry("SpamLink", SensitiveWordLevel.NORMAL)));

        SensitiveCheckResult result = matcher.match(List.of("这是一条普通标题", "正文含 SPAMLINK 与 违禁词 示例"));

        assertTrue(result.hit());
        assertEquals(SensitiveWordLevel.HIGH, result.highestLevel());
        assertEquals(List.of("spamlink", "违禁词"), result.matchedWords());
    }

    @Test
    void match_overlappingNormalPrefixAndHighLongerWord_capturesBothAndElevatesHighestLevel() {
        DfaMatcher matcher = DfaMatcher.compile(List.of(
                new DfaMatcher.WordEntry("推广", SensitiveWordLevel.NORMAL),
                new DfaMatcher.WordEntry("推广赌博", SensitiveWordLevel.HIGH)));

        SensitiveCheckResult result = matcher.match(List.of("严禁发布推广赌博链接"));

        assertTrue(result.hit());
        assertEquals(SensitiveWordLevel.HIGH, result.highestLevel());
        assertEquals(List.of("推广", "推广赌博"), result.matchedWords());
    }

    @Test
    void match_emptyDictionaryOrCleanTexts_returnsCleanResult() {
        DfaMatcher empty = DfaMatcher.compile(List.of());
        assertFalse(empty.match(List.of("任意正文")).hit());

        DfaMatcher matcher = DfaMatcher.compile(List.of(new DfaMatcher.WordEntry("高危词", SensitiveWordLevel.HIGH)));
        SensitiveCheckResult clean = matcher.match(List.of("   ", "海风与日落的正常记录"));
        assertFalse(clean.hit());
        assertNull(clean.highestLevel());
        assertTrue(clean.matches().isEmpty());
    }
}
