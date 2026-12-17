package com.landfall.module.media.internal;

import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.module.media.MediaTranscodeProperties;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import org.springframework.stereotype.Component;

/**
 * media-worker 凭据校验。
 *
 * <p>{@code /api/v1/internal/**} 已在鉴权配置中整体放行（{@code SaRouter...stop()}），该前缀上的登录态与
 * Sa-Token 注解都不再生效，因此这里的比较是内部接口的<strong>唯一</strong>防线。
 *
 * <p>先把两侧做 SHA-256 再比较，避免直接比对原文字符串泄露长度与公共前缀；
 * 服务端未配置 token 时一律拒绝，不会退化成"无密钥可调"。
 */
@Component
class WorkerTokenGuard {

    static final String HEADER_NAME = "X-Worker-Token";

    private final MediaTranscodeProperties properties;

    WorkerTokenGuard(MediaTranscodeProperties properties) {
        this.properties = properties;
    }

    void verify(String presentedToken) {
        String expectedToken = properties.workerToken();
        if (expectedToken == null || expectedToken.isBlank()) {
            throw new BusinessException(ErrorCode.MEDIA_WORKER_UNAUTHORIZED, "服务端未配置 MEDIA_WORKER_TOKEN，已拒绝内部转码调用");
        }
        if (presentedToken == null || presentedToken.isBlank()) {
            throw new BusinessException(ErrorCode.MEDIA_WORKER_UNAUTHORIZED);
        }
        if (!MessageDigest.isEqual(sha256(expectedToken), sha256(presentedToken))) {
            throw new BusinessException(ErrorCode.MEDIA_WORKER_UNAUTHORIZED);
        }
    }

    private static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 不可用", ex);
        }
    }
}
