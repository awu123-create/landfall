package com.landfall.module.media.internal.upload;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.landfall.common.id.UuidV7Generator;
import com.landfall.storage.ObjectInfo;
import com.landfall.storage.S3StorageAdapter;
import com.landfall.support.AbstractIntegrationTest;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * 双表模型两步直传全链路真库 + 真 MinIO 集成测试：申请授权仅落 PENDING 会话 → 原始 HTTP PUT 直传 →
 * 完成确认核验（大小、MIME、魔数）后短事务提交 COMMITTED 并首次写 media_assets → 幂等重放与派生图降级。
 */
@AutoConfigureMockMvc
class MediaUploadIT extends AbstractIntegrationTest {

    private final MockMvc mockMvc;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbcTemplate;
    private final S3StorageAdapter storageAdapter;
    private final HttpClient httpClient =
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final List<UUID> createdUserIds = new ArrayList<>();

    @Autowired
    MediaUploadIT(
            MockMvc mockMvc, ObjectMapper objectMapper, JdbcTemplate jdbcTemplate, S3StorageAdapter storageAdapter) {
        this.mockMvc = mockMvc;
        this.objectMapper = objectMapper;
        this.jdbcTemplate = jdbcTemplate;
        this.storageAdapter = storageAdapter;
    }

    @AfterEach
    void cleanupCreatedData() {
        for (UUID userId : createdUserIds) {
            jdbcTemplate.update("DELETE FROM posts WHERE author_id = ?", userId);
            jdbcTemplate.update("DELETE FROM media_upload_sessions WHERE uploader_id = ?", userId);
            jdbcTemplate.update("DELETE FROM media_assets WHERE uploader_id = ?", userId);
            jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", userId);
        }
        createdUserIds.clear();
    }

    @Test
    void twoStepUpload_imageWithThumbnail_completesAndIsIdempotent() throws Exception {
        UUID author = registerUser("up_img_");
        String token = login(accountOf(author));
        byte[] original = jpegBytes(96);
        byte[] thumbnail = jpegBytes(48);
        JsonNode created = createUpload(
                token,
                uploadBody(
                        "photo.jpg",
                        "image/jpeg",
                        original.length,
                        sha256Hex(original),
                        thumbnail.length,
                        sha256Hex(thumbnail)));
        UUID sessionId = UUID.fromString(created.at("/sessionId").asText());
        UUID targetAssetId = sessionTargetAssetId(sessionId);

        assertEquals("IMAGE", created.at("/mediaType").asText());
        assertEquals("PENDING", sessionRowValue(sessionId, "status"));
        assertNull(sessionRowValue(sessionId, "committed_at"));
        assertEquals(0, countAssets(targetAssetId), "未 complete 前 media_assets 必须 0 行");
        assertEquals(200, put(created.at("/originalUpload"), original));
        assertEquals(200, put(created.at("/derivedUpload"), thumbnail));

        JsonNode completed = complete(token, sessionId, Map.of("derivedUploaded", true, "width", 100, "height", 80));
        UUID assetId = UUID.fromString(completed.at("/assetId").asText());

        assertEquals(targetAssetId, assetId, "complete 后返回预分配的 targetAssetId");
        assertEquals("COMMITTED", sessionRowValue(sessionId, "status"));
        assertNotNull(sessionRowValue(sessionId, "committed_at"));
        assertEquals(1, countAssets(assetId));
        assertEquals("IMAGE", completed.at("/mediaType").asText());
        assertEquals("IMAGE", completed.at("/playMode").asText());
        assertEquals(original.length, completed.at("/sizeBytes").asLong());
        assertFalse(completed.at("/rawUrl").asText().isBlank());
        assertFalse(completed.at("/thumbUrl").asText().isBlank());
        assertNull(completed.at("/coverUrl").textValue());
        assertEquals(100, completed.at("/width").asInt());
        assertEquals(80, completed.at("/height").asInt());
        assertEquals(rowValue(assetId, "thumbnail_key"), "media/" + assetId + "/thumbnail.jpg");

        // 直读签名 URL 可取回原始字节
        assertEquals(200, httpGet(completed.at("/rawUrl").asText(), null).statusCode());
        assertArrayEquals(
                original, httpGet(completed.at("/rawUrl").asText(), null).body());

        // 幂等重放：即使携带不同参数（derivedUploaded=false）重放，也不覆盖已提交的缩略图与宽高或误删 S3 缩略图
        JsonNode replayed = complete(token, sessionId, Map.of("derivedUploaded", false));
        assertEquals(completed.at("/assetId").asText(), replayed.at("/assetId").asText());
        assertEquals(original.length, replayed.at("/sizeBytes").asLong());
        assertFalse(replayed.at("/thumbUrl").asText().isBlank());
        assertEquals(100, replayed.at("/width").asInt());
        assertEquals(1, countAssets(assetId));
        assertTrue(storageAdapter.inspect("media/" + assetId + "/thumbnail.jpg").isPresent());
    }

    @Test
    void concurrentComplete_returnsSameAssetIdAndPreservesMetadataAndThumbnail() throws Exception {
        UUID author = registerUser("up_race_");
        String token = login(accountOf(author));
        byte[] original = jpegBytes(96);
        byte[] thumbnail = jpegBytes(48);
        JsonNode created = createUpload(
                token,
                uploadBody(
                        "photo.jpg",
                        "image/jpeg",
                        original.length,
                        sha256Hex(original),
                        thumbnail.length,
                        sha256Hex(thumbnail)));
        UUID sessionId = UUID.fromString(created.at("/sessionId").asText());
        assertEquals(200, put(created.at("/originalUpload"), original));
        assertEquals(200, put(created.at("/derivedUpload"), thumbnail));
        UUID targetAssetId = sessionTargetAssetId(sessionId);

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<JsonNode>> futures = new ArrayList<>();
            for (int index = 0; index < 2; index++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    assertTrue(go.await(10, TimeUnit.SECONDS));
                    return complete(token, sessionId, Map.of("derivedUploaded", true, "width", 120, "height", 90));
                }));
            }
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            go.countDown();
            for (Future<JsonNode> future : futures) {
                JsonNode body = future.get(20, TimeUnit.SECONDS);
                assertEquals(targetAssetId.toString(), body.at("/assetId").asText());
                assertFalse(body.at("/thumbUrl").asText().isBlank());
                assertEquals(120, body.at("/width").asInt());
                assertEquals(90, body.at("/height").asInt());
            }
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(10, TimeUnit.SECONDS);
        }

        assertEquals(1, countAssets(targetAssetId));
        assertEquals("COMMITTED", sessionRowValue(sessionId, "status"));
        assertEquals("media/" + targetAssetId + "/thumbnail.jpg", rowValue(targetAssetId, "thumbnail_key"));
        assertTrue(storageAdapter
                .inspect("media/" + targetAssetId + "/thumbnail.jpg")
                .isPresent());
    }

    @Test
    void complete_beforeOriginalUploaded_isRejected30112() throws Exception {
        UUID author = registerUser("up_missing_");
        String token = login(accountOf(author));
        byte[] original = jpegBytes(64);
        JsonNode created =
                createUpload(token, uploadBody("photo.jpg", "image/jpeg", original.length, sha256Hex(original)));

        UUID sessionId = UUID.fromString(created.at("/sessionId").asText());
        UUID targetAssetId = sessionTargetAssetId(sessionId);
        completeExpecting(token, sessionId, Map.of("derivedUploaded", false), 30112, 400);
        assertEquals("PENDING", sessionRowValue(sessionId, "status"));
        assertEquals(0, countAssets(targetAssetId), "未完成确认不得落入 media_assets");
    }

    @Test
    void complete_checksumMismatchWithDeclaration_isRejected30113AndDiscardsSession() throws Exception {
        UUID author = registerUser("up_checksum_");
        String token = login(accountOf(author));
        byte[] original = jpegBytes(64);
        JsonNode created =
                createUpload(token, uploadBody("photo.jpg", "image/jpeg", original.length, sha256Hex(original)));
        UUID sessionId = UUID.fromString(created.at("/sessionId").asText());
        UUID targetAssetId = sessionTargetAssetId(sessionId);
        String objectKey = (String) sessionRowValue(sessionId, "object_key");

        // 绕开会话签发的预签名，用另一份同长度内容覆盖同一对象 Key：大小、MIME 与魔数全部合法，只有摘要对不上。
        byte[] tampered = original.clone();
        tampered[tampered.length - 1] ^= 0x55;
        var forged = storageAdapter.presignPut(objectKey, "image/jpeg", sha256Hex(tampered));
        assertEquals(200, putBytes(forged.url(), forged.headers(), tampered));

        completeExpecting(token, sessionId, Map.of("derivedUploaded", false), 30113, 400);

        assertNull(sessionRowValue(sessionId, "status"), "摘要不符必须丢弃会话");
        assertTrue(storageAdapter.inspect(objectKey).isEmpty(), "违规对象必须一并删除");
        assertEquals(0, countAssets(targetAssetId), "摘要不符不得落入 media_assets");
    }

    @Test
    void complete_sizeMismatchWithDeclaration_isRejected30113() throws Exception {
        UUID author = registerUser("up_mismatch_");
        String token = login(accountOf(author));
        byte[] original = jpegBytes(64);
        // 声明 1024 字节，实际上传 64 字节：完成确认必须拒绝
        JsonNode created = createUpload(token, uploadBody("photo.jpg", "image/jpeg", 1024, sha256Hex(original)));
        assertEquals(200, put(created.at("/originalUpload"), original));

        UUID sessionId = UUID.fromString(created.at("/sessionId").asText());
        UUID targetAssetId = sessionTargetAssetId(sessionId);
        completeExpecting(token, sessionId, Map.of("derivedUploaded", false), 30113, 400);
        assertEquals("PENDING", sessionRowValue(sessionId, "status"), "对账失败保留 PENDING 会话供客户端重传");
        assertEquals(0, countAssets(targetAssetId));
    }

    @Test
    void complete_invalidMagic_deletesSessionAndObjects30104() throws Exception {
        UUID author = registerUser("up_magic_");
        String token = login(accountOf(author));
        // 扩展名 jpg 但内容是纯文本
        byte[] fake = "definitely not a jpeg".getBytes(StandardCharsets.UTF_8);
        JsonNode created = createUpload(token, uploadBody("fake.jpg", "image/jpeg", fake.length, sha256Hex(fake)));
        assertEquals(200, put(created.at("/originalUpload"), fake));

        UUID sessionId = UUID.fromString(created.at("/sessionId").asText());
        UUID targetAssetId = sessionTargetAssetId(sessionId);
        String objectKey = (String) sessionRowValue(sessionId, "object_key");
        completeExpecting(token, sessionId, Map.of("derivedUploaded", false), 30104, 400);

        assertEquals(0, countSessions(sessionId), "魔数不符必须删除 PENDING 会话");
        assertEquals(0, countAssets(targetAssetId));
        assertTrue(storageAdapter.inspect(objectKey).isEmpty(), "违规对象必须一并删除");
    }

    @Test
    void complete_pngPixelBomb_isRejected30102AndPurged() throws Exception {
        UUID author = registerUser("up_bomb_");
        String token = login(accountOf(author));
        byte[] bomb = pngBytesWithDimensions(60_000, 60_000);
        JsonNode created = createUpload(token, uploadBody("huge.png", "image/png", bomb.length, sha256Hex(bomb)));
        assertEquals(200, put(created.at("/originalUpload"), bomb));

        UUID sessionId = UUID.fromString(created.at("/sessionId").asText());
        UUID targetAssetId = sessionTargetAssetId(sessionId);
        String objectKey = (String) sessionRowValue(sessionId, "object_key");
        completeExpecting(token, sessionId, Map.of("derivedUploaded", false), 30102, 400);

        assertEquals(0, countSessions(sessionId));
        assertEquals(0, countAssets(targetAssetId));
        assertTrue(storageAdapter.inspect(objectKey).isEmpty());
    }

    @Test
    void complete_derivedMissing_degradesToNoDerivedImage() throws Exception {
        UUID author = registerUser("up_degrade_");
        String token = login(accountOf(author));
        byte[] original = jpegBytes(64);
        byte[] thumbnail = jpegBytes(32);
        // 申请了派生缩略图但客户端没有直传，完成时 derivedUploaded = false
        JsonNode created = createUpload(
                token,
                uploadBody(
                        "photo.jpg",
                        "image/jpeg",
                        original.length,
                        sha256Hex(original),
                        thumbnail.length,
                        sha256Hex(thumbnail)));
        UUID sessionId = UUID.fromString(created.at("/sessionId").asText());
        assertEquals(200, put(created.at("/originalUpload"), original));
        // 派生对象未上传；预留对象删除按幂等处理不报错

        JsonNode completed = complete(token, sessionId, Map.of("derivedUploaded", false));
        UUID assetId = UUID.fromString(completed.at("/assetId").asText());

        assertNull(completed.at("/thumbUrl").textValue(), "未直传的派生图必须降级为 null");
        assertNull(rowValue(assetId, "thumbnail_key"));
        assertEquals("COMMITTED", sessionRowValue(sessionId, "status"), "派生缺失绝不阻断原文件完成");
        Optional<ObjectInfo> originalInfo = storageAdapter.inspect((String) rowValue(assetId, "object_key"));
        assertTrue(originalInfo.isPresent());
        assertEquals(original.length, originalInfo.get().sizeBytes());
    }

    @Test
    void complete_derivedDeclaredButAbsent_isRejected30112() throws Exception {
        UUID author = registerUser("up_dermiss_");
        String token = login(accountOf(author));
        byte[] original = jpegBytes(64);
        byte[] thumbnail = jpegBytes(32);
        JsonNode created = createUpload(
                token,
                uploadBody(
                        "photo.jpg",
                        "image/jpeg",
                        original.length,
                        sha256Hex(original),
                        thumbnail.length,
                        sha256Hex(thumbnail)));
        UUID sessionId = UUID.fromString(created.at("/sessionId").asText());
        assertEquals(200, put(created.at("/originalUpload"), original));

        completeExpecting(token, sessionId, Map.of("derivedUploaded", true), 30112, 400);
        assertEquals("PENDING", sessionRowValue(sessionId, "status"));
    }

    @Test
    void createUpload_rejectsUnsupportedExtensionAndMismatchedMime() throws Exception {
        UUID author = registerUser("up_reject_");
        String token = login(accountOf(author));

        createUploadExpecting(token, uploadBody("photo.gif", "image/gif", 64, sha256Hex(new byte[64])), 30103);
        createUploadExpecting(token, uploadBody("photo.jpg", "image/png", 64, sha256Hex(new byte[64])), 30103);
        createUploadExpecting(token, uploadBody("archive.zip", "application/zip", 64, sha256Hex(new byte[64])), 30103);
        createUploadExpecting(
                token, uploadBody("photo.jpg", "image/jpeg", 51L * 1024 * 1024, sha256Hex(new byte[64])), 30102);
    }

    @Test
    void complete_unknownSession404_andForeignSession403() throws Exception {
        UUID author = registerUser("up_own_");
        UUID stranger = registerUser("up_other_");
        String authorToken = login(accountOf(author));
        String strangerToken = login(accountOf(stranger));
        byte[] original = jpegBytes(64);
        JsonNode created =
                createUpload(authorToken, uploadBody("photo.jpg", "image/jpeg", original.length, sha256Hex(original)));
        UUID sessionId = UUID.fromString(created.at("/sessionId").asText());

        // 陌生人对别人的上传会话确认：403 / 30106
        MvcResult result = mockMvc.perform(post("/api/v1/media/uploads/{sessionId}/complete", sessionId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(HttpHeaders.AUTHORIZATION, bearer(strangerToken))
                        .content(objectMapper.writeValueAsString(Map.of("derivedUploaded", false))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(30106))
                .andReturn();
        assertNotNull(result);
        // 完全不存在的会话：404 / 30105
        mockMvc.perform(post("/api/v1/media/uploads/{sessionId}/complete", UuidV7Generator.generate())
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(HttpHeaders.AUTHORIZATION, bearer(authorToken))
                        .content(objectMapper.writeValueAsString(Map.of("derivedUploaded", false))))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30105));
    }

    private JsonNode createUpload(String token, Map<String, Object> body) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/media/uploads")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(HttpHeaders.AUTHORIZATION, bearer(token))
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).at("/data");
    }

    private void createUploadExpecting(String token, Map<String, Object> body, int expectedCode) throws Exception {
        mockMvc.perform(post("/api/v1/media/uploads")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(HttpHeaders.AUTHORIZATION, bearer(token))
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(expectedCode));
    }

    private JsonNode complete(String token, UUID sessionId, Map<String, Object> body) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/media/uploads/{sessionId}/complete", sessionId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(HttpHeaders.AUTHORIZATION, bearer(token))
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).at("/data");
    }

    private void completeExpecting(
            String token, UUID sessionId, Map<String, Object> body, int expectedCode, int httpStatus) throws Exception {
        mockMvc.perform(post("/api/v1/media/uploads/{sessionId}/complete", sessionId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(HttpHeaders.AUTHORIZATION, bearer(token))
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().is(httpStatus))
                .andExpect(jsonPath("$.code").value(expectedCode));
    }

    private int put(JsonNode target, byte[] content) {
        Map<String, String> headers = new LinkedHashMap<>();
        target.at("/headers")
                .fields()
                .forEachRemaining(
                        entry -> headers.put(entry.getKey(), entry.getValue().asText()));
        return putBytes(target.at("/url").asText(), headers, content);
    }

    private int putBytes(String url, Map<String, String> headers, byte[] content) {
        HttpRequest.Builder builder =
                HttpRequest.newBuilder(URI.create(url)).PUT(HttpRequest.BodyPublishers.ofByteArray(content));
        headers.forEach(builder::header);
        try {
            return httpClient
                    .send(builder.build(), HttpResponse.BodyHandlers.ofByteArray())
                    .statusCode();
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to PUT " + url, ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Failed to PUT " + url, ex);
        }
    }

    private HttpResponse<byte[]> httpGet(String url, String range) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url)).GET();
        if (range != null) {
            builder.header("Range", range);
        }
        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private Map<String, Object> uploadBody(String fileName, String contentType, long sizeBytes, String sha256) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("fileName", fileName);
        body.put("contentType", contentType);
        body.put("sizeBytes", sizeBytes);
        body.put("sha256", sha256);
        return body;
    }

    private Map<String, Object> uploadBody(
            String fileName,
            String contentType,
            long sizeBytes,
            String sha256,
            long derivedSize,
            String derivedSha256) {
        Map<String, Object> body = uploadBody(fileName, contentType, sizeBytes, sha256);
        body.put("derived", Map.of("contentType", "image/jpeg", "sizeBytes", derivedSize, "sha256", derivedSha256));
        return body;
    }

    private UUID sessionTargetAssetId(UUID sessionId) {
        return jdbcTemplate.queryForObject(
                "SELECT target_asset_id FROM media_upload_sessions WHERE id = ?::uuid",
                UUID.class,
                sessionId.toString());
    }

    private Object sessionRowValue(UUID sessionId, String column) {
        List<Object> values = jdbcTemplate.query(
                "SELECT " + column + " FROM media_upload_sessions WHERE id = ?::uuid",
                (resultSet, rowNum) -> resultSet.getObject(column),
                sessionId.toString());
        return values.isEmpty() ? null : values.get(0);
    }

    private Object rowValue(UUID assetId, String column) {
        List<Object> values = jdbcTemplate.query(
                "SELECT " + column + " FROM media_assets WHERE id = ?::uuid",
                (resultSet, rowNum) -> resultSet.getObject(column),
                assetId.toString());
        return values.isEmpty() ? null : values.get(0);
    }

    private int countAssets(UUID assetId) {
        Integer rows = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM media_assets WHERE id = ?::uuid", Integer.class, assetId.toString());
        return rows == null ? 0 : rows;
    }

    private int countSessions(UUID sessionId) {
        Integer rows = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM media_upload_sessions WHERE id = ?::uuid", Integer.class, sessionId.toString());
        return rows == null ? 0 : rows;
    }

    private UUID registerUser(String usernamePrefix) throws Exception {
        String username = usernamePrefix + suffix();
        String email = username + "@landfall.dev";
        MvcResult result = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                Map.of("username", username, "email", email, "password", "Pass123456"))))
                .andExpect(status().isOk())
                .andReturn();
        UUID userId = UUID.fromString(objectMapper
                .readTree(result.getResponse().getContentAsString())
                .at("/data/userId")
                .asText());
        createdUserIds.add(userId);
        return userId;
    }

    private String login(String account) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("account", account, "password", "Pass123456"))))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper
                .readTree(result.getResponse().getContentAsString())
                .at("/data/token")
                .asText();
    }

    private String accountOf(UUID userId) {
        return jdbcTemplate.queryForObject("SELECT username FROM sys_user WHERE id = ?", String.class, userId);
    }

    private static String bearer(String token) {
        return "Bearer " + token;
    }

    private static String suffix() {
        return UuidV7Generator.generate().toString().replace("-", "").substring(24);
    }

    private static byte[] jpegBytes(int length) {
        byte[] content = new byte[length];
        new java.util.Random(length).nextBytes(content);
        content[0] = (byte) 0xFF;
        content[1] = (byte) 0xD8;
        content[2] = (byte) 0xFF;
        return content;
    }

    private static byte[] pngBytesWithDimensions(int width, int height) {
        byte[] content = new byte[48];
        new java.util.Random(7).nextBytes(content);
        byte[] signature = {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};
        System.arraycopy(signature, 0, content, 0, signature.length);
        content[12] = 'I';
        content[13] = 'H';
        content[14] = 'D';
        content[15] = 'R';
        content[16] = (byte) (width >>> 24);
        content[17] = (byte) (width >>> 16);
        content[18] = (byte) (width >>> 8);
        content[19] = (byte) width;
        content[20] = (byte) (height >>> 24);
        content[21] = (byte) (height >>> 16);
        content[22] = (byte) (height >>> 8);
        content[23] = (byte) height;
        return content;
    }
}
