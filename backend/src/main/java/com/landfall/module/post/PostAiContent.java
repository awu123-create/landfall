package com.landfall.module.post;

import java.util.UUID;

/** 供 {@code module.ai} 消费的作品只读正文投影（已通过可见性校验）。 */
public record PostAiContent(UUID postId, String title, String content) {}
