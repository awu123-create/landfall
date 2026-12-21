package com.landfall.storage;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * {@link StorageAdapter} 的跨实现共享契约：内存 Fake 与真实 MinIO 实现必须给出完全一致的外部可观测行为。
 *
 * <p>实现方提供 {@link #adapter()} 与 {@link #seed(String, String, byte[])}（Fake 直写内存，S3 走真实预签名 PUT），
 * 下方默认测试方法即对 {@code inspect / readHeader / delete} 的契约语义逐一验收。
 */
public interface StorageAdapterContract {

    StorageAdapter adapter();

    /** 将对象按给定内容写入被测存储，模拟直传完成后的状态。 */
    void seed(String objectKey, String contentType, byte[] content);

    @Test
    default void inspect_missingObject_returnsEmpty() {
        String key = uniqueKey();

        Optional<ObjectInfo> info = adapter().inspect(key);

        assertTrue(info.isEmpty(), "不存在的对象应返回 empty，而不是抛异常");
    }

    @Test
    default void inspect_existingObject_reportsSizeAndContentType() {
        String key = uniqueKey();
        byte[] content = bytesOfLength(64);
        seed(key, "application/octet-stream", content);

        Optional<ObjectInfo> info = adapter().inspect(key);

        assertTrue(info.isPresent());
        assertEquals(content.length, info.get().sizeBytes());
        assertEquals("application/octet-stream", info.get().contentType());
    }

    @Test
    default void inspect_existingObject_reportsChecksumMatchingContent() {
        String key = uniqueKey();
        byte[] content = bytesOfLength(64);
        seed(key, "application/octet-stream", content);

        Optional<ObjectInfo> info = adapter().inspect(key);

        assertTrue(info.isPresent());
        assertEquals(sha256Hex(content), info.get().checksumSha256Hex(), "HEAD 必须回传对象摘要，否则上传完成时无法对账（缺失即拒绝）");
    }

    @Test
    default void readHeader_returnsLeadingBytes_whenObjectLongerThan32() {
        String key = uniqueKey();
        byte[] content = bytesOfLength(100);
        seed(key, "application/octet-stream", content);

        byte[] header = adapter().readHeader(key);

        assertEquals(StorageAdapter.HEADER_INSPECT_BYTES, header.length);
        assertArrayEquals(Arrays.copyOfRange(content, 0, StorageAdapter.HEADER_INSPECT_BYTES), header);
    }

    @Test
    default void readHeader_returnsAllBytes_whenObjectShorterThan32() {
        String key = uniqueKey();
        byte[] content = bytesOfLength(5);
        seed(key, "application/octet-stream", content);

        assertArrayEquals(content, adapter().readHeader(key));
    }

    @Test
    default void readHeader_emptyObject_returnsNoBytes() {
        String key = uniqueKey();
        seed(key, "application/octet-stream", new byte[0]);

        assertArrayEquals(new byte[0], adapter().readHeader(key));
    }

    @Test
    default void delete_existingObject_removesIt_andRepeatIsIdempotent() {
        String key = uniqueKey();
        seed(key, "application/octet-stream", bytesOfLength(10));

        adapter().delete(key);
        assertTrue(adapter().inspect(key).isEmpty(), "删除后对象应不存在");

        assertDoesNotThrow(() -> adapter().delete(key), "重复删除不得抛异常");
    }

    @Test
    default void delete_missingObject_isIdempotentNoop() {
        assertDoesNotThrow(() -> adapter().delete(uniqueKey()));
    }

    @Test
    default void delete_blankKey_isNoop() {
        assertDoesNotThrow(() -> adapter().delete(null));
        assertDoesNotThrow(() -> adapter().delete(""));
    }

    private static String uniqueKey() {
        return "contract/" + UUID.randomUUID();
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

    private static byte[] bytesOfLength(int length) {
        byte[] content = new byte[length];
        for (int index = 0; index < length; index++) {
            content[index] = (byte) index;
        }
        return content;
    }
}
