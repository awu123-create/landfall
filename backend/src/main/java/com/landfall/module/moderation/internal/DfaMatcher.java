package com.landfall.module.moderation.internal;

import com.landfall.module.moderation.SensitiveCheckResult;
import com.landfall.module.moderation.SensitiveWordLevel;
import com.landfall.module.moderation.SensitiveWordMatch;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 不可变内存 DFA 前缀树匹配器：构建完成后全只读、无锁并发安全。
 *
 * <p>匹配时忽略英文字母大小写，并在扫描过程中持续向下探测以捕获重叠长词（避免短 NORMAL 词遮蔽长 HIGH 词）。
 */
final class DfaMatcher {

    private static final DfaMatcher EMPTY = new DfaMatcher(new Node());

    private final Node root;

    private DfaMatcher(Node root) {
        this.root = root;
    }

    static DfaMatcher compile(Collection<WordEntry> entries) {
        if (entries == null || entries.isEmpty()) {
            return EMPTY;
        }
        Node root = new Node();
        for (WordEntry entry : entries) {
            if (entry == null || entry.word() == null || entry.word().isBlank() || entry.level() == null) {
                continue;
            }
            String normalized = normalizeWord(entry.word());
            Node cursor = root;
            for (int i = 0; i < normalized.length(); i++) {
                cursor = cursor.children.computeIfAbsent(normalized.charAt(i), ignored -> new Node());
            }
            cursor.terminalWord = normalized;
            // 同词若并存，保留更高级别（HIGH 优先于 NORMAL）。
            if (cursor.level == null || entry.level() == SensitiveWordLevel.HIGH) {
                cursor.level = entry.level();
            }
        }
        return root.children.isEmpty() ? EMPTY : new DfaMatcher(root);
    }

    static String normalizeWord(String raw) {
        return raw.strip().toLowerCase(Locale.ROOT);
    }

    SensitiveCheckResult match(Collection<String> texts) {
        if (root.children.isEmpty() || texts == null || texts.isEmpty()) {
            return SensitiveCheckResult.clean();
        }
        Map<String, SensitiveWordLevel> found = new LinkedHashMap<>();
        for (String text : texts) {
            if (text == null || text.isBlank()) {
                continue;
            }
            scan(text.toLowerCase(Locale.ROOT), found);
        }
        if (found.isEmpty()) {
            return SensitiveCheckResult.clean();
        }
        List<SensitiveWordMatch> matches = found.entrySet().stream()
                .map(entry -> new SensitiveWordMatch(entry.getKey(), entry.getValue()))
                .toList();
        return SensitiveCheckResult.of(matches);
    }

    private void scan(String lowered, Map<String, SensitiveWordLevel> found) {
        int length = lowered.length();
        for (int start = 0; start < length; start++) {
            Node cursor = root;
            for (int idx = start; idx < length; idx++) {
                cursor = cursor.children.get(lowered.charAt(idx));
                if (cursor == null) {
                    break;
                }
                if (cursor.terminalWord != null) {
                    found.putIfAbsent(cursor.terminalWord, cursor.level);
                }
            }
        }
    }

    record WordEntry(String word, SensitiveWordLevel level) {}

    private static final class Node {
        private final Map<Character, Node> children = new HashMap<>();
        private String terminalWord;
        private SensitiveWordLevel level;
    }
}
