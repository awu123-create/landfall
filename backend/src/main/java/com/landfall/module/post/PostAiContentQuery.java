package com.landfall.module.post;

import java.util.UUID;

/** 作品模块向 {@code module.ai} 暴露的只读门面：先经 {@link PostAccessPolicy#canView} 校验可见性，再返回标题与正文。 */
public interface PostAiContentQuery {

    /**
     * 读取指定访问者可见的作品标题与正文；不存在或无权查看统一抛 {@code 404 / 30001}。
     */
    PostAiContent getVisibleContent(UUID viewerId, UUID postId);
}
