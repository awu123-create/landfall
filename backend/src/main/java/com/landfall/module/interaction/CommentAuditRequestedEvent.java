package com.landfall.module.interaction;

import java.util.UUID;

/**
 * 正常评论发表后异步 AI 合规复查请求事件（仅父作品非私密时发布）。
 */
public record CommentAuditRequestedEvent(UUID commentId) {}
