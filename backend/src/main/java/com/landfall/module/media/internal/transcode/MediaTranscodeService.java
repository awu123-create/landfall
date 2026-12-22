package com.landfall.module.media.internal.transcode;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.module.media.TranscodeCompleteReq;
import com.landfall.module.media.TranscodeFailReq;
import com.landfall.module.media.TranscodeJobResp;
import com.landfall.module.media.internal.HlsPlaylistParser;
import com.landfall.storage.ObjectInfo;
import com.landfall.storage.PresignedRequest;
import com.landfall.storage.StorageAdapter;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * 转码任务编排：单条 CTE 原子领单（含僵尸清扫）、按世代续租签发上传凭证、成功与失败回报。
 *
 * <p>每次领单递增 {@code transcode_attempt} 并设置 {@code transcode_lease_until}；切片对象键按
 * {@code media/{assetId}/attempts/{attempt}/stream.ts} 世代隔离。complete / fail / upload-target 均校验当前
 * {@code PROCESSING + transcode_attempt}，旧 Worker 迟到回报统一返回 {@code 30114}。
 *
 * <p><strong>任何失败路径都不改 {@code play_mode}</strong>：只有 complete 成功才切 {@code HLS}。
 */
@Service
class MediaTranscodeService {

    private static final Logger log = LoggerFactory.getLogger(MediaTranscodeService.class);

    private static final String STREAM_OBJECT_TEMPLATE = "media/%s/attempts/%d/stream.ts";
    private static final String STREAM_CONTENT_TYPE = "video/mp2t";
    private static final int MAX_ERROR_REASON_LENGTH = 500;
    private static final Pattern SHA256_PATTERN = Pattern.compile("[0-9a-f]{64}");

    /**
     * 单条 PostgreSQL CTE：同时清扫超过重试上限的僵尸租约并用 {@code FOR UPDATE SKIP LOCKED} 原子抢单。
     * 空闲期一次 claim 只执行此 1 条 SQL，避免无谓事务与查询开销。
     */
    private static final String CLAIM_SQL =
            """
            WITH swept AS (
                UPDATE media_assets
                   SET transcode_status = 'FAILED',
                       transcode_lease_until = NULL,
                       updated_at = now()
                 WHERE media_type = 'VIDEO'
                   AND transcode_status = 'PROCESSING'
                   AND (transcode_lease_until IS NULL OR transcode_lease_until <= now())
                   AND transcode_attempt >= ?
            ),
            candidate AS (
                SELECT id
                  FROM media_assets
                 WHERE media_type = 'VIDEO'
                   AND object_key <> ''
                   AND object_key NOT LIKE '/%'
                   AND position('..' in object_key) = 0
                   AND object_key !~ '[[:space:][:cntrl:]]'
                   AND (
                        transcode_status = 'FALLBACK_READY'
                        OR (transcode_status = 'PROCESSING'
                            AND (transcode_lease_until IS NULL OR transcode_lease_until <= now()))
                   )
                   AND transcode_attempt < ?
                 ORDER BY created_at, id
                 LIMIT 1
                 FOR UPDATE SKIP LOCKED
            )
            UPDATE media_assets m
               SET transcode_status = 'PROCESSING',
                   transcode_attempt = m.transcode_attempt + 1,
                   transcode_lease_until = now() + make_interval(mins => ?),
                   updated_at = now()
              FROM candidate c
             WHERE m.id = c.id
            RETURNING m.id, m.object_key, m.transcode_attempt
            """;

    private static final String RENEW_LEASE_SQL =
            """
            UPDATE media_assets
               SET transcode_lease_until = now() + make_interval(mins => ?),
                   updated_at = now()
             WHERE id = ?::uuid
               AND media_type = 'VIDEO'
               AND transcode_status = 'PROCESSING'
               AND transcode_attempt = ?
            """;

    private static final String CURRENT_STATE_SQL =
            """
            SELECT transcode_status, transcode_attempt, hls_key
              FROM media_assets
             WHERE id = ?::uuid
               AND media_type = 'VIDEO'
            """;

    /** 成功回报：单条条件更新完成状态推进，同时清掉上一次失败留下的错误信息与租约。 */
    private static final String COMPLETE_SQL =
            """
            UPDATE media_assets
               SET play_mode = 'HLS',
                   transcode_status = 'READY',
                   hls_key = ?,
                   transcode_lease_until = NULL,
                   metadata = (metadata - 'transcodeError' - 'transcodeFailedAt') || ?::jsonb,
                   updated_at = now()
             WHERE id = ?::uuid
               AND media_type = 'VIDEO'
               AND transcode_status = 'PROCESSING'
               AND transcode_attempt = ?
            """;

    /** 失败回报：只改转码状态、租约与错误信息，绝不触碰 play_mode。 */
    private static final String FAIL_SQL =
            """
            UPDATE media_assets
               SET transcode_status = CASE WHEN transcode_attempt >= ? THEN 'FAILED' ELSE 'FALLBACK_READY' END,
                   transcode_lease_until = NULL,
                   metadata = metadata || ?::jsonb,
                   updated_at = now()
             WHERE id = ?::uuid
               AND media_type = 'VIDEO'
               AND transcode_status = 'PROCESSING'
               AND transcode_attempt = ?
            """;

    /** 仅用于 DeferredResult 极窄超时竞态回滚刚领取但未能投递的租约。 */
    private static final String RELEASE_CLAIM_SQL =
            """
            UPDATE media_assets
               SET transcode_status = 'FALLBACK_READY',
                   transcode_attempt = transcode_attempt - 1,
                   transcode_lease_until = NULL,
                   updated_at = now()
             WHERE id = ?::uuid
               AND media_type = 'VIDEO'
               AND transcode_status = 'PROCESSING'
               AND transcode_attempt = ?
            """;

    private static final String MARK_DIRTY_KEY_FAILED_SQL =
            """
            UPDATE media_assets
               SET transcode_status = 'FAILED',
                   transcode_lease_until = NULL,
                   metadata = metadata || jsonb_build_object('transcodeError', '对象 Key 非法'),
                   updated_at = now()
             WHERE id = ?::uuid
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
    Optional<TranscodeJobResp> claim() {
        List<ClaimCandidate> candidates = jdbcTemplate.query(
                CLAIM_SQL,
                (resultSet, rowNum) -> new ClaimCandidate(
                        resultSet.getObject("id", UUID.class),
                        resultSet.getString("object_key"),
                        resultSet.getInt("transcode_attempt")),
                properties.maxAttempts(),
                properties.maxAttempts(),
                properties.timeoutMinutes());
        if (candidates.isEmpty()) {
            return Optional.empty();
        }

        ClaimCandidate candidate = candidates.get(0);
        try {
            PresignedRequest source = storageAdapter.presignGetInternal(candidate.objectKey());
            return Optional.of(new TranscodeJobResp(
                    candidate.assetId(),
                    candidate.attempt(),
                    source.url(),
                    source.expiresAt().toString(),
                    streamKey(candidate.assetId(), candidate.attempt())));
        } catch (IllegalArgumentException ex) {
            // 脏 Key 不该让 worker 反复 500；把这一行判死并让下一轮继续领别的任务
            log.error("转码任务的对象 Key 非法，已标记失败 assetId={} key={}", candidate.assetId(), candidate.objectKey(), ex);
            jdbcTemplate.update(MARK_DIRTY_KEY_FAILED_SQL, candidate.assetId().toString());
            return Optional.empty();
        }
    }

    /**
     * 心跳续租：worker 在下载/转码/探测期间周期性调用，保证「仍在正常干活」的租约不会过期。
     *
     * <p>条件与 {@link #presignStreamUpload} 完全一致（{@code PROCESSING + transcode_attempt}）：
     * 0 行即代表世代已被别人领走，调用方必须立刻停止本地转码。
     */
    void renewLease(UUID assetId, int attempt) {
        if (attempt <= 0) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "attempt 必须大于 0");
        }
        int renewed = jdbcTemplate.update(RENEW_LEASE_SQL, properties.timeoutMinutes(), assetId.toString(), attempt);
        if (renewed != 1) {
            throw new BusinessException(ErrorCode.MEDIA_TRANSCODE_JOB_NOT_FOUND);
        }
    }

    /**
     * 为当前世代（PROCESSING）的素材续租并签发 stream.ts 直传凭证。
     */
    PresignedRequest presignStreamUpload(UUID assetId, int attempt, String sha256Hex) {
        if (attempt <= 0) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "attempt 必须大于 0");
        }
        if (sha256Hex == null || !SHA256_PATTERN.matcher(sha256Hex).matches()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "sha256 必须是 64 位小写十六进制");
        }
        int renewed = jdbcTemplate.update(RENEW_LEASE_SQL, properties.timeoutMinutes(), assetId.toString(), attempt);
        if (renewed != 1) {
            throw new BusinessException(ErrorCode.MEDIA_TRANSCODE_JOB_NOT_FOUND);
        }
        return storageAdapter.presignPutInternal(streamKey(assetId, attempt), STREAM_CONTENT_TYPE, sha256Hex);
    }

    /**
     * 转码成功回报。
     *
     * <p>顺序固定为「参数与文本校验 → 世代校验/同世代幂等重放 → 对象核验 → 条件更新」：S3 HEAD 发生在任何数据库写入之前。
     */
    void complete(UUID assetId, TranscodeCompleteReq req) {
        validateCompleteRequest(req);
        HlsPlaylistParser.validate(req.playlist(), properties.maxPlaylistBytes());

        CurrentState current = loadCurrentState(assetId);
        if (current == null) {
            throw new BusinessException(ErrorCode.MEDIA_TRANSCODE_JOB_NOT_FOUND);
        }
        String expectedHlsKey = streamKey(assetId, req.attempt());
        if (isSameGenerationReady(current, expectedHlsKey)) {
            return;
        }
        if (!"PROCESSING".equals(current.status()) || current.attempt() != req.attempt()) {
            throw new BusinessException(ErrorCode.MEDIA_TRANSCODE_JOB_NOT_FOUND);
        }

        ObjectInfo actual = inspectStream(expectedHlsKey, req.sizeBytes(), req.sha256());
        int updated = jdbcTemplate.update(
                COMPLETE_SQL, expectedHlsKey, completedMetadata(req, actual), assetId.toString(), req.attempt());
        if (updated != 1) {
            CurrentState fresh = loadCurrentState(assetId);
            if (fresh != null && isSameGenerationReady(fresh, expectedHlsKey)) {
                return;
            }
            throw new BusinessException(ErrorCode.MEDIA_TRANSCODE_JOB_NOT_FOUND);
        }
        log.info("转码完成 assetId={} attempt={} streamBytes={}", assetId, req.attempt(), actual.sizeBytes());
    }

    /**
     * 转码失败回报：未达上限回退 {@code FALLBACK_READY} 等待重领，达到上限标记 {@code FAILED}。
     *
     * @return {@code true} 表示已退回 {@code FALLBACK_READY} 可供重领
     */
    boolean fail(UUID assetId, TranscodeFailReq req) {
        if (req.attempt() <= 0) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "attempt 必须大于 0");
        }
        ObjectNode patch = objectMapper.createObjectNode();
        patch.put("transcodeError", truncateReason(req.reason()));
        patch.put("transcodeFailedAt", Instant.now().toString());

        int updated = jdbcTemplate.update(
                FAIL_SQL, properties.maxAttempts(), patch.toString(), assetId.toString(), req.attempt());
        if (updated != 1) {
            throw new BusinessException(ErrorCode.MEDIA_TRANSCODE_JOB_NOT_FOUND);
        }
        boolean retryable = req.attempt() < properties.maxAttempts();
        String nextStatus = retryable ? "FALLBACK_READY" : "FAILED";
        log.warn(
                "转码失败 assetId={} attempt={} nextStatus={} reason={}", assetId, req.attempt(), nextStatus, req.reason());
        return retryable;
    }

    /** DeferredResult 超时竞态下回滚刚领取但未投递的世代租约，避免遗留孤儿租约。 */
    void releaseClaim(UUID assetId, int attempt) {
        jdbcTemplate.update(RELEASE_CLAIM_SQL, assetId.toString(), attempt);
    }

    private void validateCompleteRequest(TranscodeCompleteReq req) {
        if (req.attempt() <= 0) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "attempt 必须大于 0");
        }
        if (req.sizeBytes() <= 0) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "sizeBytes 必须大于 0");
        }
        if (req.sha256() == null || !SHA256_PATTERN.matcher(req.sha256()).matches()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "sha256 必须是 64 位小写十六进制");
        }
        if (req.durationSeconds() != null && (!Double.isFinite(req.durationSeconds()) || req.durationSeconds() <= 0)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "durationSeconds 必须为正数");
        }
        if (req.width() != null && req.width() <= 0) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "width 必须为正整数");
        }
        if (req.height() != null && req.height() <= 0) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "height 必须为正整数");
        }
    }

    private CurrentState loadCurrentState(UUID assetId) {
        List<CurrentState> rows = jdbcTemplate.query(
                CURRENT_STATE_SQL,
                (resultSet, rowNum) -> new CurrentState(
                        resultSet.getString("transcode_status"),
                        resultSet.getInt("transcode_attempt"),
                        resultSet.getString("hls_key")),
                assetId.toString());
        return rows.isEmpty() ? null : rows.get(0);
    }

    private static boolean isSameGenerationReady(CurrentState state, String expectedHlsKey) {
        return "READY".equals(state.status()) && expectedHlsKey.equals(state.hlsKey());
    }

    private ObjectInfo inspectStream(String streamKey, long declaredSize, String declaredSha256) {
        Optional<ObjectInfo> info = storageAdapter.inspect(streamKey);
        if (info.isEmpty()) {
            throw new BusinessException(ErrorCode.MEDIA_UPLOAD_INCOMPLETE, "stream.ts 尚未上传完成");
        }
        ObjectInfo actual = info.get();
        if (actual.sizeBytes() != declaredSize) {
            throw new BusinessException(ErrorCode.MEDIA_UPLOAD_METADATA_MISMATCH);
        }
        String contentType = actual.contentType();
        if (contentType == null || !contentType.startsWith("video/")) {
            throw new BusinessException(ErrorCode.MEDIA_UPLOAD_METADATA_MISMATCH, "stream.ts 的内容类型不是视频");
        }
        if (actual.checksumSha256Hex() == null || !actual.checksumSha256Hex().equalsIgnoreCase(declaredSha256)) {
            throw new BusinessException(ErrorCode.MEDIA_UPLOAD_METADATA_MISMATCH, "stream.ts 摘要与回报不符，或对象存储未回传摘要");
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

    private static String truncateReason(String reason) {
        String normalized = reason == null ? "" : reason.strip();
        return normalized.length() <= MAX_ERROR_REASON_LENGTH
                ? normalized
                : normalized.substring(0, MAX_ERROR_REASON_LENGTH);
    }

    static String streamKey(UUID assetId, int attempt) {
        return STREAM_OBJECT_TEMPLATE.formatted(assetId, attempt);
    }

    private record ClaimCandidate(UUID assetId, String objectKey, int attempt) {}

    private record CurrentState(String status, int attempt, String hlsKey) {}
}
