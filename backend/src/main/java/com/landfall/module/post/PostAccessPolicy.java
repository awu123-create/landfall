package com.landfall.module.post;

import org.springframework.stereotype.Component;

@Component
public class PostAccessPolicy {

    public boolean canView(String viewerId, String authorId, String status, String visibility, boolean isMutualFollow) {
        // 1. 逻辑删除对所有人（含作者本人）均不可见
        if ("DELETED".equals(status)) {
            return false;
        }
        // 2. 作者本人可查看自己未删除的作品（含 PRIVATE 与 TAKEDOWN）
        if (viewerId != null && viewerId.equals(authorId)) {
            return true;
        }
        // 3. 违规下架对非作者不可见
        if ("TAKEDOWN".equals(status)) {
            return false;
        }
        // 4. 已发布作品按可见性判断
        if (!"PUBLISHED".equals(status)) {
            return false;
        }
        return switch (visibility) {
            case "PUBLIC" -> true;
            case "FRIENDS" -> viewerId != null && isMutualFollow;
            case "PRIVATE" -> false;
            default -> false;
        };
    }

    /** 互动写权限：作品必须处于已发布态且对当前访问者可见。 */
    public boolean canInteract(
            String viewerId, String authorId, String status, String visibility, boolean isMutualFollow) {
        return "PUBLISHED".equals(status) && canView(viewerId, authorId, status, visibility, isMutualFollow);
    }
}
