package com.landfall.module.interaction.internal.engagement;

import com.landfall.module.interaction.internal.rating.PostRatingService;
import com.landfall.module.post.PostViewerInteractionLookup;
import com.landfall.module.post.PostViewerInteractionState;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * {@code module.post} 详情聚合的反接查询实现：读取当前访问者在单篇作品上的赞、藏与个人打分快照。
 *
 * <p>由 {@code module.interaction} 实现并注入 {@code module.post}，保持 {@code interaction -> post}
 * 单向模块依赖无环。
 */
@Component
class PostViewerInteractionLookupImpl implements PostViewerInteractionLookup {

    private final PostLikeMapper postLikeMapper;
    private final PostCollectMapper postCollectMapper;
    private final PostRatingService postRatingService;

    PostViewerInteractionLookupImpl(
            PostLikeMapper postLikeMapper, PostCollectMapper postCollectMapper, PostRatingService postRatingService) {
        this.postLikeMapper = postLikeMapper;
        this.postCollectMapper = postCollectMapper;
        this.postRatingService = postRatingService;
    }

    @Override
    public PostViewerInteractionState lookup(UUID viewerId, UUID postId) {
        boolean liked = postLikeMapper.existsLike(postId, viewerId);
        boolean collected = postCollectMapper.existsCollect(postId, viewerId);
        Integer myRating = postRatingService.findUserScore(postId, viewerId).orElse(null);
        return new PostViewerInteractionState(liked, collected, myRating);
    }
}
