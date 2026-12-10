package com.landfall.module.post;

/**
 * 管理后台标签列表的筛选条件。
 */
public record TagAdminQuery(String keyword, Integer page, Integer pageSize) {}
