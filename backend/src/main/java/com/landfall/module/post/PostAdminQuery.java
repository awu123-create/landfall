package com.landfall.module.post;

import java.util.UUID;

/**
 * 管理后台作品列表的筛选条件：状态、形态、作者与标题/正文关键词，均为可选。
 */
public record PostAdminQuery(
        String status, String keyword, String postType, UUID authorId, Integer page, Integer pageSize) {}
