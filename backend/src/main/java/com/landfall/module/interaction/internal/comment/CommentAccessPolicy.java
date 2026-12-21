package com.landfall.module.interaction.internal.comment;

import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * 评论前台可见性判定策略：所有「这条评论当前访问者能不能看」的分支判断唯一收口于此。
 *
 * <p>{@code NORMAL} 对所有人可见；{@code SHADOW_HIDDEN}（阿瓦隆软隐藏）与 {@code TAKEDOWN}
 * 仅评论作者本人可见；{@code DELETED} 是用户自删/删号终态，对前台所有人不可见。
 * 子回复可见的额外前提（所属根评论对该访问者也可见）由查询层在前置校验根评论时保证。
 */
@Component
class CommentAccessPolicy {

    boolean isVisibleTo(UUID viewerId, UUID commentAuthorId, String status) {
        if ("NORMAL".equals(status)) {
            return true;
        }
        if ("DELETED".equals(status)) {
            return false;
        }
        // SHADOW_HIDDEN / TAKEDOWN：仅评论作者本人可见（后台评论治理另有权限通道，不走本判定）。
        return viewerId != null && viewerId.equals(commentAuthorId);
    }
}
