package com.landfall.module.media.internal.read;

import com.landfall.module.media.internal.transcode.MediaTranscodeProperties;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

/**
 * HLS 播放列表地址的签名与改写。
 *
 * <p>签名消息是 {@code assetId|exp} 的 HMAC-SHA256，密钥复用 worker 共享密钥且<strong>永不出服务端</strong>：
 * 没有可用密钥时 HLS 本就无法产生（转码链路全部依赖该密钥），因此这里把「密钥为空」等同于「播放列表未启用」。
 *
 * <p>播放列表文本存在 {@code media_assets.metadata.playlist}，其中切片 URI 仍是相对路径 {@code stream.ts}；
 * 因为该对象是私有桶对象，必须由服务端改写为限时预签名地址，浏览器才能取到分片。
 */
@Component
class MediaPlaylistSigner {

    private static final String PLAYLIST_PATH_TEMPLATE = "/api/v1/public/media/%s/index.m3u8?exp=%d&sig=%s";
    private static final String STREAM_URI = "stream.ts";
    private static final String HMAC_ALGORITHM = "HmacSHA256";
    private static final Pattern SIGNATURE_PATTERN = Pattern.compile("[0-9a-f]{64}");

    private final MediaTranscodeProperties properties;
    private final SecretKeySpec signingKey;

    MediaPlaylistSigner(MediaTranscodeProperties properties) {
        this.properties = properties;
        this.signingKey = properties.hasWorkerToken()
                ? new SecretKeySpec(properties.workerToken().getBytes(StandardCharsets.UTF_8), HMAC_ALGORITHM)
                : null;
    }

    boolean isEnabled() {
        return signingKey != null;
    }

    /** 详情聚合用：为素材签发带 exp 的播放列表地址；未启用签名时返回空，调用方据此不下发 hlsUrl。 */
    Optional<String> signedPlaylistPath(UUID assetId) {
        if (signingKey == null) {
            return Optional.empty();
        }
        long expiresAt = Instant.now().plusSeconds(playlistTtlSeconds()).getEpochSecond();
        return Optional.of(PLAYLIST_PATH_TEMPLATE.formatted(
                assetId, expiresAt, HexFormat.of().formatHex(hmac(assetId, expiresAt))));
    }

    /** 校验签名与有效期；签名非法、篡改与过期一律返回 false，由调用方统一回 30116。 */
    boolean verify(UUID assetId, Long expiresAt, String signature) {
        if (signingKey == null || expiresAt == null || signature == null) {
            return false;
        }
        if (!SIGNATURE_PATTERN.matcher(signature).matches()) {
            return false;
        }
        if (expiresAt < Instant.now().getEpochSecond()) {
            return false;
        }
        return MessageDigest.isEqual(hmac(assetId, expiresAt), HexFormat.of().parseHex(signature));
    }

    /** 把 m3u8 中的相对切片 URI 改写成限时预签名地址；其余行原样保留。 */
    String render(String playlist, String streamUrl) {
        return playlist.replace(STREAM_URI, streamUrl);
    }

    long playlistTtlSeconds() {
        return properties.playlistTtlMinutes() * 60L;
    }

    private byte[] hmac(UUID assetId, long expiresAt) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(signingKey);
            return mac.doFinal((assetId + "|" + expiresAt).getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException | java.security.InvalidKeyException ex) {
            throw new IllegalStateException("HmacSHA256 不可用", ex);
        }
    }
}
