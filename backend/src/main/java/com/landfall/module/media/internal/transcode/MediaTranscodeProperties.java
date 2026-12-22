package com.landfall.module.media.internal.transcode;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * 视频转码编排参数：worker 共享密钥、任务超时与重试上限、播放列表签名有效期与体积上限。
 *
 * <p>{@code worker-token} 来自环境变量 {@code MEDIA_WORKER_TOKEN}，默认空串表示未启用跨机转码：
 * 此时 {@code /api/v1/internal/media/jobs/**} 一律拒绝，主站视频保持 HTTP Range 播放。
 * 其余数值缺省即可用；显式传入非正值会在 {@code @Validated} 下启动失败，不做静默回退。
 */
@Validated
@ConfigurationProperties(prefix = "landfall.media.transcode")
public record MediaTranscodeProperties(
        String workerToken,
        String playlistSecret,
        @DefaultValue("2") @Positive int timeoutMinutes,
        @DefaultValue("3") @Positive int maxAttempts,
        @DefaultValue("10") @Positive int playlistTtlMinutes,
        @DefaultValue("65536") @Positive int maxPlaylistBytes) {

    /** 显式配置的密钥最小长度：低于此值视为配置错误，启动期直接失败。 */
    private static final int MIN_SECRET_LENGTH = 32;

    public MediaTranscodeProperties {
        workerToken = workerToken == null ? "" : workerToken.strip();
        playlistSecret = playlistSecret == null ? "" : playlistSecret.strip();
    }

    /** 未配置共享密钥时应拒绝所有领单，避免空密钥被当成"人人可调"。 */
    public boolean hasWorkerToken() {
        return !workerToken.isEmpty();
    }

    /** 显式配置的令牌必须足够长；留空表示不启用跨机转码。 */
    @AssertTrue(message = "landfall.media.transcode.worker-token must be empty or at least 32 characters") public boolean isWorkerTokenStrong() {
        return workerToken.isEmpty() || workerToken.length() >= MIN_SECRET_LENGTH;
    }

    /** 显式配置的签名密钥必须足够长；留空表示用启动期随机内存密钥。 */
    @AssertTrue(message = "landfall.media.transcode.playlist-secret must be empty or at least 32 characters") public boolean isPlaylistSecretStrong() {
        return playlistSecret.isEmpty() || playlistSecret.length() >= MIN_SECRET_LENGTH;
    }
}
