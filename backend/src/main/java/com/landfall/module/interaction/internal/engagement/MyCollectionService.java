package com.landfall.module.interaction.internal.engagement;

import com.landfall.common.api.PageQuery;
import com.landfall.common.api.PageResult;
import com.landfall.common.api.PaginationProperties;
import com.landfall.common.persistence.TransactionTemplates;
import com.landfall.module.post.CollectedPostSummary;
import com.landfall.module.post.PostInteractionSupport;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 「我的收藏」定长分页：先按收藏时间序取当前页 {@code post_collects} 记录，再批量判定作品可见性。
 *
 * <p>每页固定 2 条数据 SQL（计数 + 页切片）加一次可见性批量查询；作品已删/下架/转私密/断互关时
 * 保留收藏行但输出脱敏占位（{@code available = false}），收藏时间序不受作品状态影响。
 */
@Service
class MyCollectionService {

    private final PostCollectMapper postCollectMapper;
    private final PostInteractionSupport postInteractionSupport;
    private final PaginationProperties paginationProperties;
    private final TransactionTemplate readOnlyRepeatableReadTemplate;

    MyCollectionService(
            PostCollectMapper postCollectMapper,
            PostInteractionSupport postInteractionSupport,
            PaginationProperties paginationProperties,
            TransactionTemplate transactionTemplate) {
        this.postCollectMapper = postCollectMapper;
        this.postInteractionSupport = postInteractionSupport;
        this.paginationProperties = paginationProperties;
        this.readOnlyRepeatableReadTemplate = TransactionTemplates.readOnlyRepeatableRead(transactionTemplate);
    }

    PageResult<MyCollectedPostRow> page(UUID userId, Integer page, Integer pageSize) {
        return readOnlyRepeatableReadTemplate.execute(status -> pageInSnapshot(userId, page, pageSize));
    }

    private PageResult<MyCollectedPostRow> pageInSnapshot(UUID userId, Integer page, Integer pageSize) {
        PageQuery query = paginationProperties.resolve(page, pageSize);
        long total = postCollectMapper.countByUser(userId);
        if (total == 0) {
            return PageResult.of(List.of(), query, 0);
        }
        List<PostCollectMapper.CollectedAtRow> rows =
                postCollectMapper.selectPageByUser(userId, query.offset(), query.pageSize());
        if (rows.isEmpty()) {
            return PageResult.of(List.of(), query, total);
        }
        List<UUID> postIds =
                rows.stream().map(PostCollectMapper.CollectedAtRow::postId).toList();
        Map<UUID, CollectedPostSummary> summaries =
                postInteractionSupport.findViewableCollectionSummaries(userId, postIds);
        List<MyCollectedPostRow> items = new ArrayList<>(rows.size());
        for (PostCollectMapper.CollectedAtRow row : rows) {
            Instant collectedAt =
                    row.collectedAt() == null ? null : row.collectedAt().toInstant();
            CollectedPostSummary summary = summaries.get(row.postId());
            items.add(
                    summary != null
                            ? MyCollectedPostRow.availableOf(summary, collectedAt)
                            : MyCollectedPostRow.unavailableOf(row.postId(), collectedAt));
        }
        return PageResult.of(items, query, total);
    }
}
