package com.landfall.common.persistence;

/** PostgreSQL {@code ILIKE ... ESCAPE '\'} 模糊检索模式构造工具。 */
public final class SqlPatterns {

    private SqlPatterns() {}

    /**
     * 将用户输入关键词转为安全的包含匹配模式（{@code %escaped%}），空白输入返回 {@code null}。
     *
     * <p>调用方 SQL 需显式声明 {@code ESCAPE '\'}。
     */
    public static String containsIlike(String rawKeyword) {
        if (rawKeyword == null || rawKeyword.isBlank()) {
            return null;
        }
        String escaped =
                rawKeyword.strip().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
        return "%" + escaped + "%";
    }
}
