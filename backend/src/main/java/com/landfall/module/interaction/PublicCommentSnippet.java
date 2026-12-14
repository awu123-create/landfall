package com.landfall.module.interaction;

import java.util.UUID;

/**
 * 详情页 AI 总结可用的公开评论摘录（仅包含公开根下的 {@code NORMAL} 评论）。
 */
public record PublicCommentSnippet(UUID commentId, String authorNickname, String content) {}
