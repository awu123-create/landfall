package com.landfall.module.media;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

/**
 * 供作品模块批量读取作品封面与按展示顺序读取媒体明细的跨模块公开门面。
 *
 * <p>返回的 URL 均通过对象存储适配器在本地签发为限时预签名读取地址（零网络 N+1），调用方不得直接查询 {@code media_assets} 表。
 */
public class MediaAssetQuery {

    private final Function<Collection<UUID>, Map<UUID, String>> coverUrlLookup;
    private final Function<UUID, List<MediaAssetView>> postMediaLookup;

    public MediaAssetQuery(
            Function<Collection<UUID>, Map<UUID, String>> coverUrlLookup,
            Function<UUID, List<MediaAssetView>> postMediaLookup) {
        this.coverUrlLookup = Objects.requireNonNull(coverUrlLookup, "coverUrlLookup must not be null");
        this.postMediaLookup = Objects.requireNonNull(postMediaLookup, "postMediaLookup must not be null");
    }

    /**
     * 批量读取每篇作品首条已绑定素材的限时封面 URL（图文优先缩略图回退原图，视频取封面且无封面时不返回条目）。
     */
    public Map<UUID, String> findCoverUrlsByPostIds(Collection<UUID> postIds) {
        Objects.requireNonNull(postIds, "postIds must not be null");
        if (postIds.isEmpty()) {
            return Map.of();
        }
        return Map.copyOf(coverUrlLookup.apply(Set.copyOf(postIds)));
    }

    /**
     * 按 {@code sort_order, created_at, id} 顺序返回指定作品已绑定的全部媒体明细。
     */
    public List<MediaAssetView> findByPostId(UUID postId) {
        Objects.requireNonNull(postId, "postId must not be null");
        return List.copyOf(postMediaLookup.apply(postId));
    }
}
