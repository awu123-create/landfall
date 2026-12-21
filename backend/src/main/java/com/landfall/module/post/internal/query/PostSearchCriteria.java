package com.landfall.module.post.internal.query;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * 多维检索条件。
 *
 * <p>契约要求「至少一个筛选条件成立」：全为空时由控制器返回 {@code 400} / {@code 10400}，
 * 避免无参调用退化成全表导出。
 *
 * @param keyword 关键词，匹配标题与正文（{@code ILIKE}）
 * @param tagIds 标签集合，语义为 **AND**（作品必须同时带全部标签）
 * @param from 发布日起点（含），按 {@code Asia/Shanghai} 折算
 * @param to 发布日终点（含当日整天），按 {@code Asia/Shanghai} 折算
 * @param contentType 内容形态过滤
 */
record PostSearchCriteria(String keyword, List<UUID> tagIds, LocalDate from, LocalDate to, String contentType) {

    boolean isEmpty() {
        return (keyword == null || keyword.isBlank())
                && (tagIds == null || tagIds.isEmpty())
                && from == null
                && to == null
                && (contentType == null || contentType.isBlank());
    }
}
