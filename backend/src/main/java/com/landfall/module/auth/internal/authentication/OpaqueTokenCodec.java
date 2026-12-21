package com.landfall.module.auth.internal.authentication;

import java.security.SecureRandom;
import java.util.Base64;

public final class OpaqueTokenCodec {

    private static final int TOKEN_BYTE_LENGTH = 32;
    private static final int TOKEN_LENGTH = 43;
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final Base64.Encoder URL_ENCODER = Base64.getUrlEncoder().withoutPadding();

    private OpaqueTokenCodec() {}

    public static String generate() {
        byte[] bytes = new byte[TOKEN_BYTE_LENGTH];
        SECURE_RANDOM.nextBytes(bytes);
        return URL_ENCODER.encodeToString(bytes);
    }

    /**
     * 校验令牌是否满足本系统不透明令牌的字符集与长度约束，避免空白或畸形 Bearer 头穿透查询会话存储。
     */
    public static boolean isWellFormed(String token) {
        if (token == null || token.length() != TOKEN_LENGTH) {
            return false;
        }
        for (int i = 0; i < token.length(); i++) {
            char c = token.charAt(i);
            boolean urlSafeBase64 =
                    (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-' || c == '_';
            if (!urlSafeBase64) {
                return false;
            }
        }
        return true;
    }
}
