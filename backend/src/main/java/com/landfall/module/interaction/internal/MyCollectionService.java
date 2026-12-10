package com.landfall.module.interaction.internal;

import com.landfall.common.api.PageQuery;
import com.landfall.common.api.PageResult;
import com.landfall.common.api.PaginationProperties;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** 「我的收藏」作品列表：复用 post_collects 与 posts 的单次 JOIN 查询。 */
@Service
class MyCollectionService {

    private final MyCollectionMapper myCollectionMapper;
    private final PaginationProperties paginationProperties;

    MyCollectionService(MyCollectionMapper myCollectionMapper, PaginationProperties paginationProperties) {
        this.myCollectionMapper = myCollectionMapper;
        this.paginationProperties = paginationProperties;
    }

    PageResult<MyCollectedPostRow> page(UUID userId, Integer page, Integer pageSize) {
        PageQuery query = paginationProperties.resolve(page, pageSize);
        long total = myCollectionMapper.countMyCollections(userId);
        var items = myCollectionMapper.selectMyCollections(userId, query.offset(), query.pageSize());
        return PageResult.of(items, query, total);
    }
}
