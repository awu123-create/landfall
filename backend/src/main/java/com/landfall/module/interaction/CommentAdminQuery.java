package com.landfall.module.interaction;

import java.util.UUID;

/** 管理后台评论列表查询条件：作品 ID、评论状态与正文关键词均为可选。 */
public record CommentAdminQuery(UUID postId, String status, String keyword, Integer page, Integer pageSize) {}
