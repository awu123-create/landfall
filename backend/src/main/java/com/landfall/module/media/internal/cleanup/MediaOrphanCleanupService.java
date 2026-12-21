package com.landfall.module.media.internal.cleanup;

import com.landfall.module.media.internal.MediaProperties;
import com.landfall.storage.StorageAdapter;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * 清理「先传后绑」留下的孤儿素材：上传超过保留期仍未绑定任何作品的 {@code media_assets} 行
 * （含完成确认后未绑定的素材与半途放弃、{@code uploaded_at IS NULL} 的直传意向行）。
 *
 * <p>先按 {@code post_id IS NULL} 条件原子删除数据库行（{@code DELETE ... RETURNING}），再尽力删除对象存储文件：
 * 删除语句自带 {@code post_id IS NULL} 谓词且内层用 {@code FOR UPDATE SKIP LOCKED} 跳过发帖事务尚未提交的绑定行，
 * 即使清理与发布并发，也不会误删刚被绑定的素材。
 * 文件清理失败只记日志，不回滚数据库行——记录消失后前端不会再展示，残留对象可由运维兜底。
 */
@Service
class MediaOrphanCleanupService {

    private static final Logger log = LoggerFactory.getLogger(MediaOrphanCleanupService.class);

    private static final String DELETE_BATCH_SQL =
            """
            DELETE FROM media_assets
             WHERE post_id IS NULL
               AND id IN (
                   SELECT id
                     FROM media_assets
                    WHERE post_id IS NULL
                      AND created_at < now() - make_interval(hours => ?)
                    ORDER BY created_at
                    LIMIT ?
                    FOR UPDATE SKIP LOCKED
               )
             RETURNING id, object_key, thumbnail_key, cover_key, hls_key
            """;

    private final JdbcTemplate jdbcTemplate;
    private final StorageAdapter storageAdapter;
    private final MediaProperties mediaProperties;

    MediaOrphanCleanupService(
            JdbcTemplate jdbcTemplate, StorageAdapter storageAdapter, MediaProperties mediaProperties) {
        this.jdbcTemplate = jdbcTemplate;
        this.storageAdapter = storageAdapter;
        this.mediaProperties = mediaProperties;
    }

    /**
     * 分批清理超期孤儿素材。
     *
     * @return 本次实际清理的素材条数
     */
    int cleanupExpiredOrphans() {
        int deleted = 0;
        while (true) {
            List<OrphanAsset> batch = deleteBatch();
            if (batch.isEmpty()) {
                return deleted;
            }
            batch.forEach(this::deleteObjects);
            deleted += batch.size();
            if (batch.size() < mediaProperties.cleanupBatchSize()) {
                return deleted;
            }
        }
    }

    private List<OrphanAsset> deleteBatch() {
        return jdbcTemplate.query(
                DELETE_BATCH_SQL,
                (resultSet, rowNum) -> map(resultSet),
                mediaProperties.orphanRetentionHours(),
                mediaProperties.cleanupBatchSize());
    }

    private void deleteObjects(OrphanAsset asset) {
        for (String objectKey : asset.objectKeys()) {
            try {
                storageAdapter.delete(objectKey);
            } catch (RuntimeException ex) {
                // 数据库行已删，对象清理失败只告警不回滚；对象存储故障不该让清理任务整体失败。
                log.warn("媒体对象清理失败 assetId={} objectKey={} reason={}", asset.id(), objectKey, ex.getMessage());
            }
        }
    }

    private static OrphanAsset map(ResultSet resultSet) throws SQLException {
        return new OrphanAsset(
                resultSet.getObject("id", UUID.class),
                resultSet.getString("object_key"),
                resultSet.getString("thumbnail_key"),
                resultSet.getString("cover_key"),
                resultSet.getString("hls_key"));
    }

    private record OrphanAsset(UUID id, String objectKey, String thumbnailKey, String coverKey, String hlsKey) {

        List<String> objectKeys() {
            // cover_key / hls_key 对图片恒为 NULL，List.of 不接受 null，这里先过滤
            return Stream.of(objectKey, thumbnailKey, coverKey, hlsKey)
                    .filter(Objects::nonNull)
                    .toList();
        }
    }
}
