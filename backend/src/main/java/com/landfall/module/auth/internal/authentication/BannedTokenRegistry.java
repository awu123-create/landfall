package com.landfall.module.auth.internal.authentication;

import cn.dev33.satoken.stp.StpUtil;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Collection;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * 封禁会话撤销登记表：用 SHA-256 摘要标记已被封禁踢下线的 Token，使旧 Token 持续返回封禁态而非会话过期。
 */
@Component
public class BannedTokenRegistry {

    static final String KEY_PREFIX = "landfall:auth:banned-token:";
    private static final String BANNED_VALUE = "1";
    private static final long TTL_GRACE_SECONDS = 60L;

    private final StringRedisTemplate stringRedisTemplate;

    BannedTokenRegistry(StringRedisTemplate stringRedisTemplate) {
        this.stringRedisTemplate = stringRedisTemplate;
    }

    public List<String> snapshotTokens(UUID userId) {
        return List.copyOf(new LinkedHashSet<>(StpUtil.getTokenValueListByLoginId(userId.toString())));
    }

    public void markBannedTokens(Collection<String> tokens) {
        for (String token : tokens) {
            markBannedToken(token);
        }
    }

    public void revokeTokens(Collection<String> tokens) {
        for (String token : tokens) {
            StpUtil.logoutByTokenValue(token);
        }
    }

    public void revokeAndMarkToken(String token) {
        try {
            markBannedToken(token);
        } finally {
            StpUtil.logoutByTokenValue(token);
        }
    }

    public boolean isBanKicked(String token) {
        return Boolean.TRUE.equals(stringRedisTemplate.hasKey(banKey(token)));
    }

    private void markBannedToken(String token) {
        long remainingSeconds = StpUtil.getTokenTimeout(token);
        if (remainingSeconds > 0) {
            stringRedisTemplate
                    .opsForValue()
                    .set(banKey(token), BANNED_VALUE, Duration.ofSeconds(remainingSeconds + TTL_GRACE_SECONDS));
        } else if (remainingSeconds == -1L) {
            stringRedisTemplate.opsForValue().set(banKey(token), BANNED_VALUE);
        }
    }

    private String banKey(String token) {
        return KEY_PREFIX + sha256Hex(token);
    }

    private static String sha256Hex(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 不可用", ex);
        }
    }
}
