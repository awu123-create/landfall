package com.landfall.module.moderation.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.landfall.module.moderation.SensitiveCheckResult;
import com.landfall.module.moderation.SensitiveWordLevel;
import com.landfall.module.moderation.SensitiveWordMatch;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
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

    @Test
    void match_agreesWithBruteForceOracleAcrossRandomizedOverlappingDictionaries() {
        SplittableRandom random = new SplittableRandom(0x5EED_DFA1L);
        List<String> lexemePool = List.of(
                "违禁",
                "禁词",
                "违禁词",
                "赌博",
                "推广",
                "推广赌博",
                "敏感词",
                "spam",
                "SpamLink",
                "ads",
                "bad_ads",
                "2026",
                "666",
                "#tag",
                "tag",
                "a/b",
                "100%off",
                "%off");

        for (int round = 0; round < 300; round++) {
            int entryCount = random.nextInt(0, 26);
            List<DfaMatcher.WordEntry> entries = new ArrayList<>(entryCount);
            Set<String> usedWords = new HashSet<>();
            for (int i = 0; i < entryCount; i++) {
                String lexeme = random.nextInt(4) == 0 && !entries.isEmpty()
                        ? deriveOverlappingVariant(
                                entries.get(random.nextInt(entries.size())).word(), random)
                        : lexemePool.get(random.nextInt(lexemePool.size()));
                String normalized = lexeme.strip().toLowerCase(Locale.ROOT);
                if (normalized.isEmpty() || !usedWords.add(normalized)) {
                    continue;
                }
                entries.add(new DfaMatcher.WordEntry(
                        maybeCased(normalized, random),
                        random.nextBoolean() ? SensitiveWordLevel.HIGH : SensitiveWordLevel.NORMAL));
            }
            DfaMatcher matcher = DfaMatcher.compile(entries);

            int textCount = random.nextInt(1, 5);
            List<String> texts = new ArrayList<>(textCount);
            for (int t = 0; t < textCount; t++) {
                texts.add(randomText(entries, lexemePool, random));
            }

            SensitiveCheckResult result = matcher.match(texts);
            SensitiveCheckResult oracle = bruteForceOracle(entries, texts);
            String context = "round " + round + " entries=" + entries + " texts=" + texts;

            assertEquals(oracle.hit(), result.hit(), context);
            assertEquals(oracle.highestLevel(), result.highestLevel(), context);
            assertEquals(Set.copyOf(oracle.matchedWords()), Set.copyOf(result.matchedWords()), context);
        }
    }

    /**
     * 朴素真值函数：与生产 DFA 同口径地归一化文本后逐词 {@code indexOf} 子串检查，
     * 汇总去重命中词集合与最高等级（HIGH 支配 NORMAL），作为对拍基准。
     */
    private static SensitiveCheckResult bruteForceOracle(List<DfaMatcher.WordEntry> entries, List<String> texts) {
        Map<String, SensitiveWordLevel> levelsByWord = new HashMap<>();
        for (DfaMatcher.WordEntry entry : entries) {
            String normalized = entry.word().strip().toLowerCase(Locale.ROOT);
            if (normalized.isEmpty()) {
                continue;
            }
            // 同词并存时保留更高级别，与 DfaMatcher#compile 的覆盖规则一致。
            levelsByWord.merge(
                    normalized, entry.level(), (current, next) -> next == SensitiveWordLevel.HIGH ? next : current);
        }
        Map<String, SensitiveWordLevel> hits = new LinkedHashMap<>();
        for (String text : texts) {
            if (text == null) {
                continue;
            }
            String lowered = text.toLowerCase(Locale.ROOT);
            for (Map.Entry<String, SensitiveWordLevel> word : levelsByWord.entrySet()) {
                if (lowered.contains(word.getKey())) {
                    hits.putIfAbsent(word.getKey(), word.getValue());
                }
            }
        }
        if (hits.isEmpty()) {
            return SensitiveCheckResult.clean();
        }
        List<SensitiveWordMatch> matches = hits.entrySet().stream()
                .map(hit -> new SensitiveWordMatch(hit.getKey(), hit.getValue()))
                .toList();
        return SensitiveCheckResult.of(matches);
    }

    /** 从已有词派生前缀/子串/加符号变体，制造重叠词典。 */
    private static String deriveOverlappingVariant(String base, SplittableRandom random) {
        String lowered = base.toLowerCase(Locale.ROOT);
        int kind = random.nextInt(3);
        if (kind == 0 && lowered.length() > 1) {
            return lowered.substring(random.nextInt(1, lowered.length()));
        }
        if (kind == 1 && lowered.length() > 2) {
            int from = random.nextInt(0, lowered.length() - 1);
            int to = random.nextInt(from + 1, lowered.length());
            return lowered.substring(from, to);
        }
        return "#" + lowered;
    }

    private static String maybeCased(String word, SplittableRandom random) {
        if (random.nextInt(4) != 0) {
            return word;
        }
        StringBuilder cased = new StringBuilder(word.length());
        for (char ch : word.toCharArray()) {
            cased.append(random.nextBoolean() ? Character.toUpperCase(ch) : ch);
        }
        return cased.toString();
    }

    private static String randomText(
            List<DfaMatcher.WordEntry> entries, List<String> lexemePool, SplittableRandom random) {
        int segments = random.nextInt(0, 5);
        if (segments == 0) {
            return random.nextBoolean() ? "" : " ";
        }
        StringBuilder text = new StringBuilder();
        String[] fillers = {"", " ", "海风与日落", "normal text", "_", "#", "%"};
        for (int s = 0; s < segments; s++) {
            text.append(fillers[random.nextInt(fillers.length)]);
            if (!entries.isEmpty() && random.nextInt(3) != 0) {
                text.append(
                        maybeCased(entries.get(random.nextInt(entries.size())).word(), random));
            } else {
                text.append(maybeCased(lexemePool.get(random.nextInt(lexemePool.size())), random));
            }
        }
        return text.toString();
    }
}
