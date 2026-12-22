package com.landfall.storage;

import java.time.Instant;
import java.util.Arrays;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 纯内存 {@link StorageAdapter} 测试替身：免容器单测与共享契约测试使用。
 *
 * <p>刻意不加 {@code @Component}，绝不污染生产与 {@code @SpringBootTest} 组件扫描。
 */
public final class FakeStorageAdapter implements StorageAdapter {

    private final ConcurrentHashMap<String, StoredObject> objects = new ConcurrentHashMap<>();

    /** 测试辅助：直接落一个对象，模拟“客户端已完成直传”后的存储状态。 */
    public void putObject(String objectKey, String contentType, byte[] content) {
        objects.put(objectKey, new StoredObject(contentType, content.clone()));
    }

    /** 测试辅助：判断对象是否仍存在。 */
    public boolean contains(String objectKey) {
        return objects.containsKey(objectKey);
    }

    @Override
    public PresignedRequest presignPut(String objectKey, String contentType, String sha256Hex) {
        return new PresignedRequest(
                "PUT",
                "fake-storage://" + objectKey,
                Map.of("Content-Type", contentType),
                Instant.now().plusSeconds(600));
    }

    @Override
    public PresignedRequest presignGet(String objectKey) {
        return new PresignedRequest(
                "GET", "fake-storage://" + objectKey, Map.of(), Instant.now().plusSeconds(900));
    }

    @Override
    public Optional<ObjectInfo> inspect(String objectKey) {
        StoredObject stored = objects.get(objectKey);
        return stored == null
                ? Optional.empty()
                : Optional.of(
                        new ObjectInfo(stored.content().length, stored.contentType(), sha256Hex(stored.content())));
    }

    @Override
    public byte[] readHeader(String objectKey) {
        StoredObject stored = objects.get(objectKey);
        if (stored == null) {
            return new byte[0];
        }
        return Arrays.copyOf(stored.content(), Math.min(HEADER_INSPECT_BYTES, stored.content().length));
    }

    @Override
    public void delete(String objectKey) {
        if (objectKey == null || objectKey.isBlank()) {
            return;
        }
        objects.remove(objectKey);
    }

    private static String sha256Hex(byte[] content) {
        try {
            return java.util.HexFormat.of()
                    .formatHex(
                            java.security.MessageDigest.getInstance("SHA-256").digest(content));
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    public record StoredObject(String contentType, byte[] content) {}
}
