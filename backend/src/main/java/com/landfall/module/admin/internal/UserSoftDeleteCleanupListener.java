package com.landfall.module.admin.internal;

import com.landfall.module.auth.UserSoftDeletedEvent;
import com.landfall.module.interaction.UserInteractionCleanupService;
import com.landfall.module.post.PostInteractionSupport;
import com.landfall.module.post.PostModerationService;
import com.landfall.module.social.UserFollowCleanupService;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 用户软删级联的同步事务事件编排器：在软删用户同一数据库事务内按单一确定锁序清理其全部业务数据。
 *
 * <p>必须用普通同步 {@link EventListener}（严禁 {@code @Async} 或事务提交后钩子）：软删回滚时，
 * 各监听方已写库的联动数据一并回滚；在触碰任何 {@code posts} 行前先把「该用户互动过的他人作品」与「该用户本人创作的作品」
 * 合并按 UUID 升序一次性加 {@code FOR NO KEY UPDATE}，即便两名互赞作者被并发软删也绝无 {@code AB-BA} 锁环。
 */
@Component
class UserSoftDeleteCleanupListener {

    private final UserFollowCleanupService userFollowCleanupService;
    private final UserInteractionCleanupService userInteractionCleanupService;
    private final PostModerationService postModerationService;
    private final PostInteractionSupport postInteractionSupport;

    UserSoftDeleteCleanupListener(
            UserFollowCleanupService userFollowCleanupService,
            UserInteractionCleanupService userInteractionCleanupService,
            PostModerationService postModerationService,
            PostInteractionSupport postInteractionSupport) {
        this.userFollowCleanupService = userFollowCleanupService;
        this.userInteractionCleanupService = userInteractionCleanupService;
        this.postModerationService = postModerationService;
        this.postInteractionSupport = postInteractionSupport;
    }

    @EventListener
    @Transactional(propagation = Propagation.MANDATORY, rollbackFor = Exception.class)
    public void onUserSoftDeleted(UserSoftDeletedEvent event) {
        UUID userId = event.userId();
        userFollowCleanupService.removeAllForUser(userId);

        Set<UUID> allTouchedPosts = new HashSet<>(userInteractionCleanupService.findAffectedPostIds(userId));
        allTouchedPosts.addAll(postModerationService.findActivePostIdsByAuthor(userId));
        postInteractionSupport.lockPostsInOrder(allTouchedPosts);

        userInteractionCleanupService.removeAllForUser(userId);
        postModerationService.softDeleteAllByAuthor(userId);
    }
}
