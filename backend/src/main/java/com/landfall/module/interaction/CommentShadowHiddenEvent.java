package com.landfall.module.interaction;

import java.util.List;
import java.util.UUID;

/**
 * 评论命中一般敏感词进入阿瓦隆 {@code SHADOW_HIDDEN}（{@code MANUAL_REVIEW}）的同事务留痕事件。
 */
public record CommentShadowHiddenEvent(UUID commentId, UUID postId, List<String> matchedWords) {}
