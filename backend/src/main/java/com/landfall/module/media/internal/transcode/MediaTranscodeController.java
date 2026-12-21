package com.landfall.module.media.internal.transcode;

import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.module.media.TranscodeCompleteReq;
import com.landfall.module.media.TranscodeFailReq;
import com.landfall.module.media.TranscodeUploadTargetReq;
import com.landfall.module.media.TranscodeUploadTargetResp;
import com.landfall.storage.PresignedRequest;
import io.swagger.v3.oas.annotations.Hidden;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * media-worker 专用内部接口。
 *
 * <p>该前缀在 {@code AuthConfig} 中被整体放行（{@code SaRouter...stop()}），因此鉴权完全依赖
 * {@link WorkerTokenGuard#verify}；同时标 {@link Hidden}，不进 OpenAPI 契约——领单的“无任务”是 204 空响应，
 * 与契约测试「200 响应必须是 ApiResponse 信封」的规则天然冲突。
 */
@Hidden
@Tag(name = "media-internal", description = "媒体转码内部接口（media-worker 专用，需 X-Worker-Token）")
@RestController
@RequestMapping("/api/v1/internal/media/jobs")
class MediaTranscodeController {

    private static final Pattern SHA256_PATTERN = Pattern.compile("[0-9a-f]{64}");

    private final WorkerTokenGuard workerTokenGuard;
    private final MediaTranscodeService mediaTranscodeService;
    private final MediaTranscodeCoordinator mediaTranscodeCoordinator;

    @Autowired
    MediaTranscodeController(
            WorkerTokenGuard workerTokenGuard,
            MediaTranscodeService mediaTranscodeService,
            MediaTranscodeCoordinator mediaTranscodeCoordinator) {
        this.workerTokenGuard = workerTokenGuard;
        this.mediaTranscodeService = mediaTranscodeService;
        this.mediaTranscodeCoordinator = mediaTranscodeCoordinator;
    }

    MediaTranscodeController(WorkerTokenGuard workerTokenGuard, MediaTranscodeService mediaTranscodeService) {
        this(workerTokenGuard, mediaTranscodeService, new MediaTranscodeCoordinator(mediaTranscodeService));
    }

    @PostMapping("/claim")
    Object claim(
            @RequestHeader(name = WorkerTokenGuard.HEADER_NAME, required = false) String workerToken,
            @RequestParam(name = "waitSeconds", defaultValue = "0") int waitSeconds) {
        workerTokenGuard.verify(workerToken);
        return mediaTranscodeCoordinator.claim(waitSeconds);
    }

    @PostMapping("/{assetId}/renew")
    ResponseEntity<Void> renew(
            @PathVariable UUID assetId,
            @RequestHeader(name = WorkerTokenGuard.HEADER_NAME, required = false) String workerToken,
            @RequestParam(name = "attempt", defaultValue = "0") int attempt) {
        workerTokenGuard.verify(workerToken);
        mediaTranscodeService.renewLease(assetId, attempt);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{assetId}/upload-target")
    TranscodeUploadTargetResp uploadTarget(
            @PathVariable UUID assetId,
            @RequestHeader(name = WorkerTokenGuard.HEADER_NAME, required = false) String workerToken,
            @RequestBody TranscodeUploadTargetReq req) {
        workerTokenGuard.verify(workerToken);
        if (req.sha256() == null || !SHA256_PATTERN.matcher(req.sha256()).matches()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "sha256 必须是 64 位小写十六进制");
        }
        PresignedRequest request = mediaTranscodeService.presignStreamUpload(assetId, req.attempt(), req.sha256());
        return new TranscodeUploadTargetResp(
                MediaTranscodeService.streamKey(assetId, req.attempt()),
                request.method(),
                request.url(),
                request.headers(),
                request.expiresAt().toString());
    }

    @PostMapping("/{assetId}/complete")
    ResponseEntity<Void> complete(
            @PathVariable UUID assetId,
            @RequestHeader(name = WorkerTokenGuard.HEADER_NAME, required = false) String workerToken,
            @RequestBody TranscodeCompleteReq req) {
        workerTokenGuard.verify(workerToken);
        if (req.playlist() == null || req.playlist().isBlank()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "playlist 不能为空");
        }
        if (req.sizeBytes() <= 0) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "sizeBytes 必须大于 0");
        }
        if (req.sha256() == null || !SHA256_PATTERN.matcher(req.sha256()).matches()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "sha256 必须是 64 位小写十六进制");
        }
        if (req.attempt() <= 0) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "attempt 必须大于 0");
        }
        mediaTranscodeService.complete(assetId, req);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{assetId}/fail")
    ResponseEntity<Void> fail(
            @PathVariable UUID assetId,
            @RequestHeader(name = WorkerTokenGuard.HEADER_NAME, required = false) String workerToken,
            @RequestBody TranscodeFailReq req) {
        workerTokenGuard.verify(workerToken);
        if (mediaTranscodeService.fail(assetId, req)) {
            mediaTranscodeCoordinator.onVideoAvailable();
        }
        return ResponseEntity.noContent().build();
    }
}
