package com.landfall.module.post;

import org.springframework.stereotype.Component;

@Component
public class PostAccessPolicy {

    public boolean canView(String viewerId, String authorId, String status, String visibility, boolean isMutualFollow) {
        // 1. 作者本人永远可以看
        if (viewerId != null && viewerId.equals(authorId)) {
            return true;
        }
        // 2. 逻辑删除不可见
        if ("DELETED".equals(status)) {
            return false;
        }
        // 3. 违规下架不可见
        if ("TAKEDOWN".equals(status)) {
            return false;
        }
        // 4. 根据可见性判断
        return switch (visibility) {
            case "PUBLIC" -> true;
            case "FRIENDS" -> viewerId != null && isMutualFollow;
            case "PRIVATE" -> false;
            default -> false;
        };
    }
}
