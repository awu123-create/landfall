package com.landfall.module.interaction;

import java.util.List;
import java.util.UUID;

/** 互动模块向 {@code module.ai} 暴露的只读门面：按当前访问者可见范围读取评论纯文本列表。 */
public interface CommentAiContentQuery {

    /**
     * 读取指定作品下对当前访问者可见的前 {@code limit} 条评论纯文本（最多 50 条），
     * 严格排除他人 {@code SHADOW_HIDDEN} 评论及已下架、已删除评论。
     */
    List<String> listVisibleCommentContents(UUID viewerId, UUID postId, int limit);
}
