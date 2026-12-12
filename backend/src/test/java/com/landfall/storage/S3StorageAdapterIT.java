package com.landfall.storage;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.landfall.support.AbstractIntegrationTest;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * 真实 MinIO（本机 {@code localhost:9000}，独立临时桶）上的 {@link S3StorageAdapter} 验收：
 *
 * <p>除共享契约（inspect / readHeader / delete）外，重点验证预签名直传的三条硬性要求——
 * ① 携带返回签名头发 PUT 返回 200 且对象内容一致；② 篡改任意 1 字节被 MinIO 拒绝；③ 篡改或漏传签名头被 403 拒绝；
 * 以及预签名 GET 的全量 {@code 200} 与 {@code Range} 分片 {@code 206}。
 */
class S3StorageAdapterIT extends AbstractIntegrationTest implements StorageAdapterContract {

    private final S3StorageAdapter s3StorageAdapter;
    private final HttpClient httpClient =
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    @Autowired
    S3StorageAdapterIT(S3StorageAdapter s3StorageAdapter) {
        this.s3StorageAdapter = s3StorageAdapter;
    }

    @Override
    public StorageAdapter adapter() {
        return s3StorageAdapter;
    }

    @Override
    public void seed(String objectKey, String contentType, byte[] content) {
        PresignedRequest presigned = s3StorageAdapter.presignPut(objectKey, contentType, sha256Hex(content));
        int status = put(httpClient, presigned, content);
        assertEquals(200, status, "预签名 PUT 应成功写入: " + objectKey);
    }

    @Test
    void presignedPut_withSignedHeaders_returns200AndObjectMatches() throws Exception {
        String objectKey = uniqueKey();
        byte[] content = jpegBytes();
        PresignedRequest presigned = s3StorageAdapter.presignPut(objectKey, "image/jpeg", sha256Hex(content));

        int status = put(httpClient, presigned, content);

        assertEquals(200, status);
        var info = s3StorageAdapter.inspect(objectKey);
        assertTrue(info.isPresent());
        assertEquals(content.length, info.get().sizeBytes());
        assertEquals("image/jpeg", info.get().contentType());
        HttpResponse<byte[]> stored =
                httpGet(s3StorageAdapter.presignGet(objectKey).url(), null);
        assertEquals(200, stored.statusCode());
        assertArrayEquals(content, stored.body());
    }

    @Test
    void presignedPut_rejectsTamperedContent() {
        String objectKey = uniqueKey();
        byte[] content = jpegBytes();
        PresignedRequest presigned = s3StorageAdapter.presignPut(objectKey, "image/jpeg", sha256Hex(content));

        content[0] = (byte) (content[0] ^ 0x55);
        int status = put(httpClient, presigned, content);

        assertTrue(status >= 400, "篡改 1 字节必须被对象存储拒绝，实际响应: " + status);
        assertTrue(s3StorageAdapter.inspect(objectKey).isEmpty(), "被拒写入不得残留对象");
    }

    @Test
    void presignedPut_rejectsMissingSignedHeader() {
        String objectKey = uniqueKey();
        byte[] content = jpegBytes();
        PresignedRequest presigned = s3StorageAdapter.presignPut(objectKey, "image/jpeg", sha256Hex(content));

        // 逐个漏传每个签名头，对象存储都必须拒绝（缺失即验签失败）
        for (String headerName : presigned.headers().keySet()) {
            Map<String, String> dropped = new java.util.HashMap<>(presigned.headers());
            dropped.remove(headerName);
            int status = put(httpClient, presigned.url(), dropped, content);
            assertTrue(status >= 400, "漏传签名头 " + headerName + " 必须被拒绝，实际: " + status);
        }
        assertTrue(s3StorageAdapter.inspect(objectKey).isEmpty());
    }

    @Test
    void presignedPut_rejectsTamperedSignedHeader() {
        String objectKey = uniqueKey();
        byte[] content = jpegBytes();
        PresignedRequest presigned = s3StorageAdapter.presignPut(objectKey, "image/jpeg", sha256Hex(content));

        Map<String, String> tampered = new java.util.HashMap<>(presigned.headers());
        for (Map.Entry<String, String> header : tampered.entrySet()) {
            // 篡改任一签名头的值：改 1 个字符
            tampered.put(header.getKey(), header.getValue() + "x");
            break;
        }
        int status = put(httpClient, presigned.url(), tampered, content);

        assertEquals(403, status, "篡改签名头必须被 403 拒绝");
        assertTrue(s3StorageAdapter.inspect(objectKey).isEmpty());
    }

    @Test
    void presignedGet_servesFullObject200AndRangeSlice206() throws Exception {
        String objectKey = uniqueKey();
        byte[] content = jpegBytes();
        seed(objectKey, "image/jpeg", content);

        PresignedRequest presigned = s3StorageAdapter.presignGet(objectKey);

        HttpResponse<byte[]> full = httpGet(presigned.url(), null);
        assertEquals(200, full.statusCode());
        assertArrayEquals(content, full.body());

        HttpResponse<byte[]> slice = httpGet(presigned.url(), "bytes=2-9");
        assertEquals(206, slice.statusCode());
        assertArrayEquals(java.util.Arrays.copyOfRange(content, 2, 10), slice.body());
    }

    private HttpResponse<byte[]> httpGet(String url, String range) throws IOException, InterruptedException {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url)).GET();
        if (range != null) {
            builder.header("Range", range);
        }
        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private static int put(HttpClient client, PresignedRequest presigned, byte[] content) {
        return put(client, presigned.url(), presigned.headers(), content);
    }

    private static int put(HttpClient client, String url, Map<String, String> headers, byte[] content) {
        HttpRequest.Builder builder =
                HttpRequest.newBuilder(URI.create(url)).PUT(HttpRequest.BodyPublishers.ofByteArray(content));
        headers.forEach(builder::header);
        try {
            return client.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray())
                    .statusCode();
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to PUT " + url, ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Failed to PUT " + url, ex);
        }
    }

    private static String uniqueKey() {
        return "it/" + UUID.randomUUID() + "/original.jpg";
    }

    private static byte[] jpegBytes() {
        // 标准 JPEG 头部 + 伪随机体：内容本身无须是合法图片，适配器层只看字节
        byte[] content = new byte[96];
        new java.util.Random(42).nextBytes(content);
        content[0] = (byte) 0xFF;
        content[1] = (byte) 0xD8;
        content[2] = (byte) 0xFF;
        return content;
    }
}
