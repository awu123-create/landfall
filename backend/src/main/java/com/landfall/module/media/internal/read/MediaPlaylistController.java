package com.landfall.module.media.internal.read;

import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.storage.PresignedRequest;
import com.landfall.storage.StorageAdapter;
import io.swagger.v3.oas.annotations.Hidden;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * HLS 播放列表读取：返回改写后的 m3u8 文本，切片 URI 已替换为限时预签名地址。
 *
 * <p>该端点靠 {@code exp + sig} 防伪造，不校验登录态（原生 {@code <video>} 与 hls.js 无法附加请求头）；
 * 可见性由详情接口与播放列表服务双层把关——作品下架/软删后旧签名立即返回 {@code 404 / 30115}。
 *
 * <p>响应体是 m3u8 文本而非 JSON，与「200 响应必须是 {@code ApiResponse} 信封」的契约不变量冲突，
 * 因此与内部转码接口一样标 {@link Hidden}，契约层面的语义写在 {@code docs/specs/media-hls-playlist.md}。
 */
@Hidden
@Tag(name = "media-playlist", description = "HLS 播放列表（签名地址，不校验登录态）")
@RestController
@RequestMapping("/api/v1/public/media")
class MediaPlaylistController {

    private static final MediaType HLS_MEDIA_TYPE =
            MediaType.parseMediaType("application/vnd.apple.mpegurl;charset=UTF-8");

    private final MediaPlaylistSigner mediaPlaylistSigner;
    private final MediaPlaylistService mediaPlaylistService;
    private final StorageAdapter storageAdapter;

    MediaPlaylistController(
            MediaPlaylistSigner mediaPlaylistSigner,
            MediaPlaylistService mediaPlaylistService,
            StorageAdapter storageAdapter) {
        this.mediaPlaylistSigner = mediaPlaylistSigner;
        this.mediaPlaylistService = mediaPlaylistService;
        this.storageAdapter = storageAdapter;
    }

    @GetMapping("/{assetId}/index.m3u8")
    ResponseEntity<byte[]> playlist(
            @PathVariable UUID assetId,
            @RequestParam(name = "exp", required = false) Long expiresAt,
            @RequestParam(name = "sig", required = false) String signature) {
        if (!mediaPlaylistSigner.isEnabled() || !mediaPlaylistSigner.verify(assetId, expiresAt, signature)) {
            throw new BusinessException(ErrorCode.MEDIA_PLAYLIST_SIGNATURE_INVALID);
        }

        MediaPlaylistService.ReadyPlaylist ready = mediaPlaylistService
                .findReadyPlaylist(assetId)
                .orElseThrow(() -> new BusinessException(ErrorCode.MEDIA_PLAYLIST_NOT_READY));

        PresignedRequest presigned = storageAdapter.presignGet(ready.hlsKey());
        byte[] body =
                mediaPlaylistSigner.render(ready.playlist(), presigned.url()).getBytes(StandardCharsets.UTF_8);

        Instant now = Instant.now();
        long maxAgeSeconds = Math.max(
                0L,
                Math.min(
                        expiresAt - now.getEpochSecond(),
                        Duration.between(now, presigned.expiresAt()).getSeconds() - 5L));

        return ResponseEntity.ok()
                .contentType(HLS_MEDIA_TYPE)
                .cacheControl(
                        CacheControl.maxAge(Duration.ofSeconds(maxAgeSeconds)).cachePrivate())
                .body(body);
    }
}
