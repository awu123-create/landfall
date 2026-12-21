package com.landfall.module.media.internal.read;

import com.landfall.module.media.MediaAssetQuery;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 把模块内查询服务装配为跨模块公开门面 {@link MediaAssetQuery}；作品模块只依赖门面，不触碰 {@code media_assets}。
 */
@Configuration
class MediaAssetQueryConfig {

    @Bean
    MediaAssetQuery mediaAssetQuery(MediaAssetQueryService queryService) {
        return new MediaAssetQuery(queryService::findCoverUrlsByPostIds, queryService::findByPostId);
    }
}
