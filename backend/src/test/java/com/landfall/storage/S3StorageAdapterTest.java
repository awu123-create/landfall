package com.landfall.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.util.unit.DataSize;

/**
 * 免容器单测：只覆盖纯本地离线行为（入参校验与预签名输出形状），不发起任何网络调用。
 *
 * <p>构造 {@code S3StorageAdapter} 不会触发桶就绪检查（{@code @PostConstruct} 仅在 Spring 装配时执行），
 * 预签名计算本身零网络；真实桶交互由 {@code S3StorageAdapterIT} 对本机 MinIO 验收。
 */
class S3StorageAdapterTest {

    private final S3StorageAdapter adapter = new S3StorageAdapter(properties());

    @Test
    void presignPut_rejectsInvalidObjectKeys() {
        assertThrows(IllegalArgumentException.class, () -> adapter.presignPut(null, "image/jpeg", sha256Of("a")));
        assertThrows(IllegalArgumentException.class, () -> adapter.presignPut("  ", "image/jpeg", sha256Of("a")));
        assertThrows(IllegalArgumentException.class, () -> adapter.presignPut("/leading", "image/jpeg", sha256Of("a")));
        assertThrows(IllegalArgumentException.class, () -> adapter.presignPut("a/../b", "image/jpeg", sha256Of("a")));
        assertThrows(
                IllegalArgumentException.class,
                () -> adapter.presignPut("with space.jpg", "image/jpeg", sha256Of("a")));
        assertThrows(
                IllegalArgumentException.class, () -> adapter.presignPut("with\ttab.jpg", "image/jpeg", sha256Of("a")));
    }

    @Test
    void presignPut_rejectsBlankContentType() {
        assertThrows(
                IllegalArgumentException.class, () -> adapter.presignPut("media/a/original.jpg", " ", sha256Of("a")));
        assertThrows(
                IllegalArgumentException.class, () -> adapter.presignPut("media/a/original.jpg", null, sha256Of("a")));
    }

    @Test
    void presignPut_rejectsNonCanonicalSha256Hex() {
        assertThrows(
                IllegalArgumentException.class,
                () -> adapter.presignPut("media/a/original.jpg", "image/jpeg", "ABCDEF"));
        assertThrows(
                IllegalArgumentException.class, () -> adapter.presignPut("media/a/original.jpg", "image/jpeg", null));
        // 大写十六进制不合法
        String uppercase = sha256Of("a").toUpperCase(java.util.Locale.ROOT);
        assertThrows(
                IllegalArgumentException.class,
                () -> adapter.presignPut("media/a/original.jpg", "image/jpeg", uppercase));
        // 长度不足 64
        assertThrows(
                IllegalArgumentException.class,
                () -> adapter.presignPut("media/a/original.jpg", "image/jpeg", "0".repeat(63)));
    }

    @Test
    void presignPut_returnsPutRequestWithoutHostHeader() {
        String objectKey = "media/" + UUID.randomUUID() + "/original.jpg";

        PresignedRequest request = adapter.presignPut(objectKey, "image/jpeg", sha256Of("content"));

        assertEquals("PUT", request.method());
        assertTrue(request.url().contains(objectKey), "URL 应包含对象 key: " + request.url());
        assertTrue(request.expiresAt().isAfter(java.time.Instant.now()), "过期时间应在未来");
        for (Map.Entry<String, String> header : request.headers().entrySet()) {
            assertFalse("host".equalsIgnoreCase(header.getKey()), "签名头必须剔除 host: " + request.headers());
        }
        assertTrue(
                request.headers().containsKey("Content-Type")
                        || request.headers().keySet().stream().anyMatch("content-type"::equalsIgnoreCase),
                "Content-Type 必须出现在签名头里: " + request.headers());
    }

    @Test
    void presignGet_returnsGetRequestWithoutHostHeader() {
        String objectKey = "media/" + UUID.randomUUID() + "/original.jpg";

        PresignedRequest request = adapter.presignGet(objectKey);

        assertEquals("GET", request.method());
        assertTrue(request.url().contains(objectKey));
        for (Map.Entry<String, String> header : request.headers().entrySet()) {
            assertFalse("host".equalsIgnoreCase(header.getKey()), "签名头必须剔除 host: " + request.headers());
        }
    }

    @Test
    void delete_blankKey_isIdempotentNoop() {
        // 空串删除按契约静默幂等，不得抛异常也不得发起网络调用
        adapter.delete(null);
        adapter.delete("");
    }

    private static String sha256Of(String content) {
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(content.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(digest);
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private static StorageProperties properties() {
        return new StorageProperties(
                URI.create("http://localhost:9000"),
                URI.create("http://localhost:9000"),
                "us-east-1",
                "landfall-test",
                "landfall",
                "test-secret",
                true,
                true,
                Duration.ofMinutes(10),
                Duration.ofMinutes(15),
                DataSize.ofMegabytes(50),
                java.util.List.of("jpg", "jpeg", "png", "mp4"));
    }
}
