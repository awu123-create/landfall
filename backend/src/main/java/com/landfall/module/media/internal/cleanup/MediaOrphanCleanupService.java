package com.landfall.module.media.internal.cleanup;

import com.landfall.module.media.internal.MediaProperties;
import com.landfall.storage.StorageAdapter;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 孤儿清理：分别回收超期 {@code PENDING} 上传会话与超期未绑定且无有效转码租约的 {@code media_assets}。
 *
 * <p>两路都先按 {@code (created_at, id)} 游标做无锁候选扫描，再对每条候选记录开启<strong>单行级短事务</strong>：
 * {@code FOR UPDATE SKIP LOCKED} 复核仍满足清理条件 → 删除确定性 S3 对象 → <strong>仅当该行全部 S3 对象删除无异常成功时</strong>
 * 在同一行锁保护下删除数据库行。这样既彻底消除「批量扫描放锁后、删 S3 前并发绑定/提交/领单导致正式对象被误删」的 TOCTOU 窗口，
 * 又不在整批 200 行上长时间占锁，且 S3 故障时保留 DB 行并在游标推进下绝不死循环。
 */
@Service
class MediaOrphanCleanupService {

    private static final Logger log = LoggerFactory.getLogger(MediaOrphanCleanupService.class);
    private static final UUID CURSOR_START_ID = new UUID(0L, 0L);
    private static final OffsetDateTime CURSOR_START_TIME = Instant.EPOCH.atOffset(ZoneOffset.UTC);

    private static final String SCAN_PENDING_SESSION_CURSORS_SQL =
            """
            SELECT id, created_at
              FROM media_upload_sessions
             WHERE status = 'PENDING'
               AND created_at < now() - make_interval(hours => ?)
               AND (created_at, id) > (?::timestamptz, ?::uuid)
             ORDER BY created_at, id
             LIMIT ?
            """;

    private static final String LOCK_SINGLE_PENDING_SESSION_SQL =
            """
            SELECT id, object_key, derived_key
              FROM media_upload_sessions
             WHERE id = ?::uuid
               AND status = 'PENDING'
               AND created_at < now() - make_interval(hours => ?)
             FOR UPDATE SKIP LOCKED
            """;

    private static final String DELETE_PENDING_SESSION_SQL =
            "DELETE FROM media_upload_sessions WHERE id = ?::uuid AND status = 'PENDING'";

    private static final String SCAN_ORPHAN_ASSET_CURSORS_SQL =
            """
            SELECT id, created_at
              FROM media_assets
             WHERE post_id IS NULL
               AND created_at < now() - make_interval(hours => ?)
               AND (transcode_status <> 'PROCESSING'
                    OR transcode_lease_until IS NULL
                    OR transcode_lease_until <= now())
               AND (created_at, id) > (?::timestamptz, ?::uuid)
             ORDER BY created_at, id
             LIMIT ?
            """;

    private static final String LOCK_SINGLE_ORPHAN_ASSET_SQL =
            """
            SELECT id, object_key, thumbnail_key, cover_key, hls_key, transcode_attempt
              FROM media_assets
             WHERE id = ?::uuid
               AND post_id IS NULL
               AND created_at < now() - make_interval(hours => ?)
               AND (transcode_status <> 'PROCESSING'
                    OR transcode_lease_until IS NULL
                    OR transcode_lease_until <= now())
             FOR UPDATE SKIP LOCKED
            """;

    private static final String DELETE_ORPHAN_ASSET_SQL =
            """
            DELETE FROM media_assets
             WHERE id = ?::uuid
               AND post_id IS NULL
               AND (transcode_status <> 'PROCESSING'
                    OR transcode_lease_until IS NULL
                    OR transcode_lease_until <= now())
            """;

    private final JdbcTemplate jdbcTemplate;
    private final StorageAdapter storageAdapter;
    private final MediaProperties mediaProperties;
    private final TransactionTemplate transactionTemplate;

    MediaOrphanCleanupService(
            JdbcTemplate jdbcTemplate,
            StorageAdapter storageAdapter,
            MediaProperties mediaProperties,
            PlatformTransactionManager transactionManager) {
        this.jdbcTemplate = jdbcTemplate;
        this.storageAdapter = storageAdapter;
        this.mediaProperties = mediaProperties;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    /**
     * 分批清理超期上传会话与孤儿素材。
     *
     * @return 本次实际删除的数据库记录数（会话 + 素材）
     */
    int cleanupExpiredOrphans() {
        return cleanupExpiredSessions() + cleanupExpiredAssets();
    }

    private int cleanupExpiredSessions() {
        int deleted = 0;
        Cursor cursor = Cursor.start();
        while (true) {
            List<Cursor> batch = jdbcTemplate.query(
                    SCAN_PENDING_SESSION_CURSORS_SQL,
                    (resultSet, rowNum) -> mapCursor(resultSet),
                    mediaProperties.orphanRetentionHours(),
                    cursor.createdAt(),
                    cursor.id().toString(),
                    mediaProperties.cleanupBatchSize());
            if (batch.isEmpty()) {
                return deleted;
            }
            for (Cursor candidate : batch) {
                deleted += cleanupSingleSession(candidate.id());
            }
            cursor = batch.get(batch.size() - 1);
            if (batch.size() < mediaProperties.cleanupBatchSize()) {
                return deleted;
            }
        }
    }

    private int cleanupSingleSession(UUID sessionId) {
        Integer count = transactionTemplate.execute(status -> {
            List<LockedSession> locked = jdbcTemplate.query(
                    LOCK_SINGLE_PENDING_SESSION_SQL,
                    (resultSet, rowNum) -> new LockedSession(
                            resultSet.getObject("id", UUID.class),
                            resultSet.getString("object_key"),
                            resultSet.getString("derived_key")),
                    sessionId.toString(),
                    mediaProperties.orphanRetentionHours());
            if (locked.isEmpty()) {
                return 0;
            }
            LockedSession session = locked.get(0);
            boolean objectsDeleted = deleteObjects(
                    session.id(), nonNullKeys(session.objectKey(), session.derivedKey()), "uploadSession");
            if (!objectsDeleted) {
                return 0;
            }
            return jdbcTemplate.update(DELETE_PENDING_SESSION_SQL, session.id().toString());
        });
        return count == null ? 0 : count;
    }

    private int cleanupExpiredAssets() {
        int deleted = 0;
        Cursor cursor = Cursor.start();
        while (true) {
            List<Cursor> batch = jdbcTemplate.query(
                    SCAN_ORPHAN_ASSET_CURSORS_SQL,
                    (resultSet, rowNum) -> mapCursor(resultSet),
                    mediaProperties.orphanRetentionHours(),
                    cursor.createdAt(),
                    cursor.id().toString(),
                    mediaProperties.cleanupBatchSize());
            if (batch.isEmpty()) {
                return deleted;
            }
            for (Cursor candidate : batch) {
                deleted += cleanupSingleAsset(candidate.id());
            }
            cursor = batch.get(batch.size() - 1);
            if (batch.size() < mediaProperties.cleanupBatchSize()) {
                return deleted;
            }
        }
    }

    private int cleanupSingleAsset(UUID assetId) {
        Integer count = transactionTemplate.execute(status -> {
            List<LockedAsset> locked = jdbcTemplate.query(
                    LOCK_SINGLE_ORPHAN_ASSET_SQL,
                    (resultSet, rowNum) -> mapLockedAsset(resultSet),
                    assetId.toString(),
                    mediaProperties.orphanRetentionHours());
            if (locked.isEmpty()) {
                return 0;
            }
            LockedAsset asset = locked.get(0);
            boolean objectsDeleted = deleteObjects(asset.id(), asset.objectKeys(), "mediaAsset");
            if (!objectsDeleted) {
                return 0;
            }
            return jdbcTemplate.update(DELETE_ORPHAN_ASSET_SQL, asset.id().toString());
        });
        return count == null ? 0 : count;
    }

    private boolean deleteObjects(UUID rowId, List<String> objectKeys, String rowKind) {
        boolean allDeleted = true;
        for (String objectKey : objectKeys) {
            try {
                storageAdapter.delete(objectKey);
            } catch (RuntimeException ex) {
                // 任一对象删除异常都保留整行 DB 记录待下次重试，避免丢账；游标前进保证本次不死循环。
                log.warn(
                        "媒体孤儿对象清理失败 rowKind={} rowId={} objectKey={} reason={}",
                        rowKind,
                        rowId,
                        objectKey,
                        ex.getMessage());
                allDeleted = false;
            }
        }
        return allDeleted;
    }

    private static Cursor mapCursor(ResultSet resultSet) throws SQLException {
        return new Cursor(
                resultSet.getObject("created_at", OffsetDateTime.class), resultSet.getObject("id", UUID.class));
    }

    private static LockedAsset mapLockedAsset(ResultSet resultSet) throws SQLException {
        return new LockedAsset(
                resultSet.getObject("id", UUID.class),
                resultSet.getString("object_key"),
                resultSet.getString("thumbnail_key"),
                resultSet.getString("cover_key"),
                resultSet.getString("hls_key"),
                resultSet.getInt("transcode_attempt"));
    }

    private static List<String> nonNullKeys(String... keys) {
        List<String> result = new ArrayList<>();
        for (String key : keys) {
            if (key != null && !key.isBlank()) {
                result.add(key);
            }
        }
        return result;
    }

    private record Cursor(OffsetDateTime createdAt, UUID id) {

        static Cursor start() {
            return new Cursor(CURSOR_START_TIME, CURSOR_START_ID);
        }
    }

    private record LockedSession(UUID id, String objectKey, String derivedKey) {}

    private record LockedAsset(
            UUID id, String objectKey, String thumbnailKey, String coverKey, String hlsKey, int transcodeAttempt) {

        List<String> objectKeys() {
            Set<String> keys = new LinkedHashSet<>(nonNullKeys(objectKey, thumbnailKey, coverKey, hlsKey));
            for (int attempt = 1; attempt <= Math.max(0, transcodeAttempt); attempt++) {
                keys.add("media/%s/attempts/%d/stream.ts".formatted(id, attempt));
            }
            keys.add("media/%s/stream.ts".formatted(id));
            return List.copyOf(keys);
        }
    }
}
