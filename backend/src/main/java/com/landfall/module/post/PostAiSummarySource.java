package com.landfall.module.post;

import java.util.List;
import java.util.UUID;

/**
 * 供 {@code module.ai} 在通过 {@link PostAccessPolicy} 鉴权后读取的作品总结素材。
 */
public record PostAiSummarySource(
        UUID postId, String title, String content, String postType, List<String> tagNames, String authorNickname) {}
