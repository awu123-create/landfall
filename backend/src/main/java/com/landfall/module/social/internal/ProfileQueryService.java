package com.landfall.module.social.internal;

import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.common.api.PageQuery;
import com.landfall.common.api.PageResult;
import com.landfall.common.api.PaginationProperties;
import com.landfall.module.auth.UserDirectory;
import com.landfall.module.auth.UserSummary;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * 公开主页与关注/粉丝列表读取：游客可读，登录时叠加当前访问者的关注状态。
 *
 * <p>列表先把一页的关注关系 id 取出来，再批量读取用户展示信息与访问者关注状态，
 * 单次请求的 SQL 数量固定，不随行数增长。</p>
 */
@Service
class ProfileQueryService {

    private final UserFollowMapper userFollowMapper;
    private final UserDirectory userDirectory;
    private final PaginationProperties paginationProperties;

    ProfileQueryService(
            UserFollowMapper userFollowMapper, UserDirectory userDirectory, PaginationProperties paginationProperties) {
        this.userFollowMapper = userFollowMapper;
        this.userDirectory = userDirectory;
        this.paginationProperties = paginationProperties;
    }

    UserProfileResp profile(UUID targetUserId, UUID viewerId) {
        UserSummary target = requireActiveUser(targetUserId);
        boolean self = targetUserId.equals(viewerId);
        boolean following = viewerId != null && !self && userFollowMapper.existsFollow(viewerId, targetUserId);
        boolean mutualFollow = following && userFollowMapper.existsFollow(targetUserId, viewerId);
        return new UserProfileResp(
                target.userId(),
                target.nickname(),
                target.avatarUrl(),
                target.bio(),
                userFollowMapper.countFollowers(targetUserId),
                userFollowMapper.countFollowing(targetUserId),
                following,
                mutualFollow,
                self);
    }

    PageResult<UserSummaryResp> followers(UUID targetUserId, UUID viewerId, Integer page, Integer pageSize) {
        requireActiveUser(targetUserId);
        PageQuery query = paginationProperties.resolve(page, pageSize);
        long total = userFollowMapper.countFollowers(targetUserId);
        List<UUID> userIds = userFollowMapper.selectFollowerIds(targetUserId, query.offset(), query.pageSize());
        return PageResult.of(summarize(userIds, viewerId), query, total);
    }

    PageResult<UserSummaryResp> following(UUID targetUserId, UUID viewerId, Integer page, Integer pageSize) {
        requireActiveUser(targetUserId);
        PageQuery query = paginationProperties.resolve(page, pageSize);
        long total = userFollowMapper.countFollowing(targetUserId);
        List<UUID> userIds = userFollowMapper.selectFollowingIds(targetUserId, query.offset(), query.pageSize());
        return PageResult.of(summarize(userIds, viewerId), query, total);
    }

    private List<UserSummaryResp> summarize(List<UUID> userIds, UUID viewerId) {
        if (userIds.isEmpty()) {
            return List.of();
        }
        Map<UUID, UserSummary> profiles = userDirectory.findAllByIds(userIds);
        Set<UUID> followed = viewerId == null ? Set.of() : userFollowMapper.selectFollowedAmong(viewerId, userIds);
        Set<UUID> followersOfViewer =
                viewerId == null ? Set.of() : userFollowMapper.selectFollowersAmong(viewerId, userIds);
        return userIds.stream()
                .map(userId -> {
                    UserSummary profile = profiles.get(userId);
                    if (profile == null) {
                        // user_follows 外键与 ON DELETE CASCADE 保证关注记录只指向存活用户，缺失说明数据被绕过约束破坏。
                        throw new IllegalStateException("follow relation points to missing user: " + userId);
                    }
                    boolean following = followed.contains(userId);
                    return new UserSummaryResp(
                            profile.userId(),
                            profile.nickname(),
                            profile.avatarUrl(),
                            profile.bio(),
                            following,
                            following && followersOfViewer.contains(userId));
                })
                .toList();
    }

    private UserSummary requireActiveUser(UUID userId) {
        return userDirectory.findById(userId).orElseThrow(() -> new BusinessException(ErrorCode.USER_NOT_FOUND));
    }
}
