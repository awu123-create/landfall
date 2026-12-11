package com.landfall.module.media.internal;

import com.landfall.common.api.BusinessException;
import com.landfall.module.media.MediaProperties;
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
 * 清理「先传后绑」留下的孤儿素材：上传超过保留期仍未绑定任何作品的 {@code media_assets}。
 *
 * <p>先按 {@code post_id IS NULL} 条件原子删除数据库行（{@code DELETE ... RETURNING}），再尽力删除磁盘文件：
 * 删除语句自带 {@code post_id IS NULL} 谓词且内层用 {@code FOR UPDATE SKIP LOCKED} 跳过发帖事务尚未提交的绑定行，
 * 即使清理与发布并发，也不会误删刚被绑定的素材。
 * 文件清理失败只记日志，不回滚数据库行——记录消失后前端不会再展示，残留文件可由运维兜底。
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
             RETURNING id, raw_url, thumb_url, cover_url, hls_url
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
            batch.forEach(this::deleteFiles);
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

    private void deleteFiles(OrphanAsset asset) {
        for (String url : asset.urls()) {
            if (url == null || url.isBlank()) {
                continue;
            }
            try {
                storageAdapter.delete(url);
            } catch (BusinessException ex) {
                log.warn("媒体文件清理失败 assetId={} url={} reason={}", asset.id(), url, ex.getMessage());
            }
        }
    }

    private static OrphanAsset map(ResultSet resultSet) throws SQLException {
        return new OrphanAsset(
                resultSet.getObject("id", UUID.class),
                resultSet.getString("raw_url"),
                resultSet.getString("thumb_url"),
                resultSet.getString("cover_url"),
                resultSet.getString("hls_url"));
    }

    private record OrphanAsset(UUID id, String rawUrl, String thumbUrl, String coverUrl, String hlsUrl) {

        List<String> urls() {
            // cover_url / hls_url 对图片恒为 NULL，List.of 不接受 null，这里先过滤
            return Stream.of(rawUrl, thumbUrl, coverUrl, hlsUrl)
                    .filter(Objects::nonNull)
                    .toList();
        }
    }
}
