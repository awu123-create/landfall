package com.landfall.module.media.internal;

import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.module.media.MediaTranscodeProperties;
import com.landfall.storage.PresignedRequest;
import com.landfall.storage.StorageAdapter;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 转码任务编排：领单（claim）与输出对象上传凭证签发。
 *
 * <p>领单把 {@code FALLBACK_READY} 或超时未回报的 {@code PROCESSING} 原子推进到 {@code PROCESSING} 并累加
 * {@code metadata.transcodeAttempts}；超过重试上限的僵尸任务在同一事务内被清扫为 {@code FAILED}。
 * <strong>任何路径都不改 {@code play_mode}</strong>：失败态始终停在 {@code RANGE}，只有 complete 成功才切 {@code HLS}。
 */
@Service
class MediaTranscodeService {

    private static final Logger log = LoggerFactory.getLogger(MediaTranscodeService.class);

    private static final String STREAM_OBJECT_TEMPLATE = "media/%s/stream.ts";
    private static final String STREAM_CONTENT_TYPE = "video/mp2t";

    /** 超过重试上限的 PROCESSING 任务直接判死，避免被无限重领。 */
    private static final String SWEEP_EXHAUSTED_SQL =
            """
            UPDATE media_assets
               SET transcode_status = 'FAILED',
                   updated_at = now()
             WHERE media_type = 'VIDEO'
               AND transcode_status = 'PROCESSING'
               AND updated_at < now() - make_interval(mins => ?)
               AND COALESCE((metadata ->> 'transcodeAttempts')::int, 0) >= ?
            """;

    /** 行锁 + SKIP LOCKED：多个 worker 并发领单时不会拿到同一行，也不会互相阻塞。 */
    private static final String CLAIM_CANDIDATE_SQL =
            """
            SELECT id, object_key
              FROM media_assets
             WHERE media_type = 'VIDEO'
               AND object_key IS NOT NULL
               AND (
                    transcode_status = 'FALLBACK_READY'
                    OR (transcode_status = 'PROCESSING'
                        AND updated_at < now() - make_interval(mins => ?))
               )
               AND COALESCE((metadata ->> 'transcodeAttempts')::int, 0) < ?
             ORDER BY created_at, id
             LIMIT 1
             FOR UPDATE SKIP LOCKED
            """;

    private static final String MARK_PROCESSING_SQL =
            """
            UPDATE media_assets
               SET transcode_status = 'PROCESSING',
                   updated_at = now(),
                   metadata = jsonb_set(
                       metadata,
                       '{transcodeAttempts}',
                       to_jsonb(COALESCE((metadata ->> 'transcodeAttempts')::int, 0) + 1),
                       true)
             WHERE id = ?::uuid
               AND (transcode_status = 'FALLBACK_READY' OR transcode_status = 'PROCESSING')
            """;

    private static final String CHECK_PROCESSING_SQL =
            """
            SELECT count(*)
              FROM media_assets
             WHERE id = ?::uuid
               AND media_type = 'VIDEO'
               AND transcode_status = 'PROCESSING'
            """;

    private final JdbcTemplate jdbcTemplate;
    private final StorageAdapter storageAdapter;
    private final MediaTranscodeProperties properties;

    MediaTranscodeService(
            JdbcTemplate jdbcTemplate, StorageAdapter storageAdapter, MediaTranscodeProperties properties) {
        this.jdbcTemplate = jdbcTemplate;
        this.storageAdapter = storageAdapter;
        this.properties = properties;
    }

    /**
     * 领取一个待转码任务；没有可领任务时返回空（控制器据此回 204）。
     */
    @Transactional
    Optional<TranscodeJobResp> claim() {
        int swept = jdbcTemplate.update(SWEEP_EXHAUSTED_SQL, properties.timeoutMinutes(), properties.maxAttempts());
        if (swept > 0) {
            log.warn("已将 {} 条超过重试上限的转码任务标记为 FAILED", swept);
        }

        List<ClaimCandidate> candidates = jdbcTemplate.query(
                CLAIM_CANDIDATE_SQL,
                (resultSet, rowNum) ->
                        new ClaimCandidate(resultSet.getObject("id", UUID.class), resultSet.getString("object_key")),
                properties.timeoutMinutes(),
                properties.maxAttempts());
        if (candidates.isEmpty()) {
            return Optional.empty();
        }

        ClaimCandidate candidate = candidates.get(0);
        int marked =
                jdbcTemplate.update(MARK_PROCESSING_SQL, candidate.assetId().toString());
        if (marked != 1) {
            // 行锁在手仍被改状态属于异常分支，放弃本次领单而不是返回脏任务
            log.warn("转码任务加锁后状态已变更，放弃领单 assetId={}", candidate.assetId());
            return Optional.empty();
        }

        PresignedRequest source = storageAdapter.presignGet(candidate.objectKey());
        return Optional.of(new TranscodeJobResp(
                candidate.assetId(), source.url(), source.expiresAt().toString(), streamKey(candidate.assetId())));
    }

    /**
     * 为已领单（PROCESSING）的素材签发 stream.ts 直传凭证。
     *
     * <p>校验状态而不是只看素材存在：避免 worker 把对象写到已被清理或已完成的素材上。
     */
    @Transactional(readOnly = true)
    PresignedRequest presignStreamUpload(UUID assetId, String sha256Hex) {
        Integer processing = jdbcTemplate.queryForObject(CHECK_PROCESSING_SQL, Integer.class, assetId.toString());
        if (processing == null || processing == 0) {
            throw new BusinessException(ErrorCode.MEDIA_TRANSCODE_JOB_NOT_FOUND);
        }
        return storageAdapter.presignPut(streamKey(assetId), STREAM_CONTENT_TYPE, sha256Hex);
    }

    static String streamKey(UUID assetId) {
        return STREAM_OBJECT_TEMPLATE.formatted(assetId);
    }

    private record ClaimCandidate(UUID assetId, String objectKey) {}
}
