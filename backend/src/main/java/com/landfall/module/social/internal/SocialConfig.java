package com.landfall.module.social.internal;

import com.landfall.module.social.MutualFollowDirectory;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 社交模块的公开门面装配：把内部关注关系查询适配成 {@link MutualFollowDirectory}。
 */
@Configuration
class SocialConfig {

    @Bean
    MutualFollowDirectory mutualFollowDirectory(UserFollowMapper userFollowMapper) {
        return new MutualFollowDirectory(
                (viewerId, candidateIds) -> {
                    Set<UUID> followed = userFollowMapper.selectFollowedAmong(viewerId, candidateIds);
                    if (followed.isEmpty()) {
                        return Set.of();
                    }
                    // 在「viewer 已关注的人」里再取反向关注者：交集即互关，第二次查询的 IN 集合已收窄。
                    return userFollowMapper.selectFollowersAmong(viewerId, followed);
                },
                (viewerId, targetUserId) -> userFollowMapper.existsFollow(viewerId, targetUserId),
                userFollowMapper::selectAllFollowed,
                userFollowMapper::selectMutualFollowIds);
    }
}
