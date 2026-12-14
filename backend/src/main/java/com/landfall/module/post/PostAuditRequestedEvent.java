package com.landfall.module.post;

import java.util.UUID;

/**
 * 作品发布或编辑后异步 AI 合规复查请求事件（仅非私密作品发布）。
 */
public record PostAuditRequestedEvent(UUID postId) {}
