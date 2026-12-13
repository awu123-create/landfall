package com.landfall.module.post;

import java.util.UUID;

/**
 * 作品详情聚合读取当前登录访问者互动状态的反接查询端口。
 *
 * <p>由 {@code module.interaction} 实现并注入，保持 {@code interaction -> post} 单向模块依赖无环。
 */
public interface PostViewerInteractionLookup {

    PostViewerInteractionState lookup(UUID viewerId, UUID postId);
}
