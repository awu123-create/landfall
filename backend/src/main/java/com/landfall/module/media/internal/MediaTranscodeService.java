package com.landfall.module.media.internal;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.module.media.MediaTranscodeProperties;
import com.landfall.storage.ObjectInfo;
import com.landfall.storage.PresignedRequest;
import com.landfall.storage.StorageAdapter;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 转码任务编排：领单（claim）、输出凭证签发、成功与失败回报。
 *
 * <p>领单把 {@code FALLBACK_READY} 或超时未回报的 {@code PROCESSING} 原子推进到 {@code PROCESSING} 并累加
 * {@code metadata.transcodeAttempts}；超过重试上限的僵尸任务在同一事务内被清扫为 {@code FAILED}。
 *
 * <p><strong>任何路径都不改 {@code play_mode}</strong>：失败态始终停在 {@code RANGE}，只有 complete 成功
 * 才切 {@code HLS}。complete 与 fail 都是条件更新（{@code WHERE transcode_status = 'PROCESSING'}），
 * 因此重复回报、超时被重新领走后迟到的回报都会被拒成 {@code 30114}，不会覆盖新状态。
 */
@Service
class MediaTranscodeService {

    private static final Logger log = LoggerFactory.getLogger(MediaTranscodeService.class);

    private static final String STREAM_OBJECT_TEMPLATE = "media/%s/stream.ts";
    private static final String STREAM_CONTENT_TYPE = "video/mp2t";
    private static final int MAX_ERROR_REASON_LENGTH = 500;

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
               -- 只挑满足对象 Key 合法性的行：历史遗留的 '/xxx' 或含空白的脏 key 不应卡死整个队列
               AND object_key <> ''
               AND object_key NOT LIKE '/%'
               AND position('..' in object_key) = 0
               AND object_key !~ '[[:space:][:cntrl:]]'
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

    /** 成功回报：单条条件更新完成状态推进，同时清掉上一次失败留下的错误信息。 */
    private static final String COMPLETE_SQL =
            """
            UPDATE media_assets
               SET play_mode = 'HLS',
                   transcode_status = 'READY',
                   hls_key = ?,
                   metadata = (metadata - 'transcodeError' - 'transcodeFailedAt') || ?::jsonb,
                   updated_at = now()
             WHERE id = ?::uuid
               AND media_type = 'VIDEO'
               AND transcode_status = 'PROCESSING'
            """;

    /** 失败回报：只改转码状态与错误信息，绝不触碰 play_mode。 */
    private static final String FAIL_SQL =
            """
            UPDATE media_assets
               SET transcode_status = ?,
                   metadata = metadata || ?::jsonb,
                   updated_at = now()
             WHERE id = ?::uuid
               AND media_type = 'VIDEO'
               AND transcode_status = 'PROCESSING'
            """;

    private static final String CURRENT_ATTEMPTS_SQL =
            """
            SELECT COALESCE((metadata ->> 'transcodeAttempts')::int, 0)
              FROM media_assets
             WHERE id = ?::uuid
               AND media_type = 'VIDEO'
               AND transcode_status = 'PROCESSING'
            """;

    private final JdbcTemplate jdbcTemplate;
    private final StorageAdapter storageAdapter;
    private final MediaTranscodeProperties properties;
    private final ObjectMapper objectMapper;

    MediaTranscodeService(
            JdbcTemplate jdbcTemplate,
            StorageAdapter storageAdapter,
            MediaTranscodeProperties properties,
            ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.storageAdapter = storageAdapter;
        this.properties = properties;
        this.objectMapper = objectMapper;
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

        try {
            PresignedRequest source = storageAdapter.presignGetInternal(candidate.objectKey());
            return Optional.of(new TranscodeJobResp(
                    candidate.assetId(), source.url(), source.expiresAt().toString(), streamKey(candidate.assetId())));
        } catch (IllegalArgumentException ex) {
            // 脏 Key 不该让 worker 反复 500；把这一行判死并让下一轮继续领别的任务
            log.error("转码任务的对象 Key 非法，已标记失败 assetId={} key={}", candidate.assetId(), candidate.objectKey(), ex);
            jdbcTemplate.update(
                    """
                    UPDATE media_assets
                       SET transcode_status = 'FAILED',
                           metadata = metadata || jsonb_build_object('transcodeError', '对象 Key 非法'),
                           updated_at = now()
                     WHERE id = ?::uuid
                    """,
                    candidate.assetId().toString());
            return Optional.empty();
        }
    }

    /**
     * 为已领单（PROCESSING）的素材签发 stream.ts 直传凭证。
     *
     * <p>校验状态而不是只看素材存在：避免 worker 把对象写到已被清理或已完成的素材上。
     */
    @Transactional(readOnly = true)
    PresignedRequest presignStreamUpload(UUID assetId, String sha256Hex) {
        requireProcessing(assetId);
        return storageAdapter.presignPutInternal(streamKey(assetId), STREAM_CONTENT_TYPE, sha256Hex);
    }

    /**
     * 转码成功回报。
     *
     * <p>顺序固定为「文本校验 → 状态校验 → 对象核验 → 条件更新」：前两步不触网，
     * 对象存储的 HEAD 请求发生在任何数据库写入之前，避免拿着行锁等网络 I/O。
     */
    void complete(UUID assetId, TranscodeCompleteReq req) {
        validatePlaylist(req.playlist());
        requireProcessing(assetId);
        ObjectInfo actual = inspectStream(assetId, req.sizeBytes());

        int updated = jdbcTemplate.update(
                COMPLETE_SQL, streamKey(assetId), completedMetadata(req, actual), assetId.toString());
        if (updated != 1) {
            throw new BusinessException(ErrorCode.MEDIA_TRANSCODE_JOB_NOT_FOUND);
        }
        log.info(
                "转码完成 assetId={} streamBytes={} attempts={}",
                assetId,
                actual.sizeBytes(),
                currentAttemptsOrZero(assetId));
    }

    /**
     * 转码失败回报：未达上限回退 {@code FALLBACK_READY} 等待重领，达到上限标记 {@code FAILED}。
     */
    void fail(UUID assetId, TranscodeFailReq req) {
        int attempts = currentAttempts(assetId);
        String nextStatus = attempts >= properties.maxAttempts() ? "FAILED" : "FALLBACK_READY";

        ObjectNode patch = objectMapper.createObjectNode();
        patch.put("transcodeError", truncateReason(req.reason()));
        patch.put("transcodeFailedAt", Instant.now().toString());

        int updated = jdbcTemplate.update(FAIL_SQL, nextStatus, patch.toString(), assetId.toString());
        if (updated != 1) {
            throw new BusinessException(ErrorCode.MEDIA_TRANSCODE_JOB_NOT_FOUND);
        }
        log.warn("转码失败 assetId={} attempts={} nextStatus={} reason={}", assetId, attempts, nextStatus, req.reason());
    }

    private void validatePlaylist(String playlist) {
        if (playlist == null || playlist.isBlank()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "playlist 不能为空");
        }
        if (playlist.getBytes(StandardCharsets.UTF_8).length > properties.maxPlaylistBytes()) {
            throw new BusinessException(ErrorCode.MEDIA_PLAYLIST_TOO_LARGE);
        }
        if (!playlist.stripLeading().startsWith("#EXTM3U")) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "播放列表必须是以 #EXTM3U 开头的 m3u8 文本");
        }
    }

    private void requireProcessing(UUID assetId) {
        Integer processing = jdbcTemplate.queryForObject(CHECK_PROCESSING_SQL, Integer.class, assetId.toString());
        if (processing == null || processing == 0) {
            throw new BusinessException(ErrorCode.MEDIA_TRANSCODE_JOB_NOT_FOUND);
        }
    }

    private ObjectInfo inspectStream(UUID assetId, long declaredSize) {
        Optional<ObjectInfo> info = storageAdapter.inspect(streamKey(assetId));
        if (info.isEmpty()) {
            throw new BusinessException(ErrorCode.MEDIA_UPLOAD_INCOMPLETE, "stream.ts 尚未上传完成");
        }
        ObjectInfo actual = info.get();
        if (actual.sizeBytes() != declaredSize) {
            throw new BusinessException(ErrorCode.MEDIA_UPLOAD_METADATA_MISMATCH);
        }
        if (actual.contentType() != null && !actual.contentType().startsWith("video/")) {
            throw new BusinessException(ErrorCode.MEDIA_UPLOAD_METADATA_MISMATCH, "stream.ts 的内容类型不是视频");
        }
        return actual;
    }

    private String completedMetadata(TranscodeCompleteReq req, ObjectInfo actual) {
        ObjectNode metadata = objectMapper.createObjectNode();
        metadata.put("playlist", req.playlist());
        metadata.put("streamSizeBytes", actual.sizeBytes());
        metadata.put("streamSha256", req.sha256());
        if (req.durationSeconds() != null) {
            metadata.put("durationSeconds", req.durationSeconds());
        }
        if (req.width() != null) {
            metadata.put("width", req.width());
        }
        if (req.height() != null) {
            metadata.put("height", req.height());
        }
        try {
            return objectMapper.writeValueAsString(metadata);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize transcode metadata", ex);
        }
    }

    private int currentAttempts(UUID assetId) {
        List<Integer> attempts = jdbcTemplate.queryForList(CURRENT_ATTEMPTS_SQL, Integer.class, assetId.toString());
        if (attempts.isEmpty()) {
            throw new BusinessException(ErrorCode.MEDIA_TRANSCODE_JOB_NOT_FOUND);
        }
        return attempts.get(0);
    }

    private int currentAttemptsOrZero(UUID assetId) {
        List<Integer> attempts = jdbcTemplate.queryForList(CURRENT_ATTEMPTS_SQL, Integer.class, assetId.toString());
        return attempts.isEmpty() ? 0 : attempts.get(0);
    }

    private static String truncateReason(String reason) {
        String normalized = reason == null ? "" : reason.strip();
        return normalized.length() <= MAX_ERROR_REASON_LENGTH
                ? normalized
                : normalized.substring(0, MAX_ERROR_REASON_LENGTH);
    }

    static String streamKey(UUID assetId) {
        return STREAM_OBJECT_TEMPLATE.formatted(assetId);
    }

    private record ClaimCandidate(UUID assetId, String objectKey) {}
}
