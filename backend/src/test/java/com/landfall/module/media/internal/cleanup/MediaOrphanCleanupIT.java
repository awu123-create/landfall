package com.landfall.module.media.internal.cleanup;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.landfall.common.id.UuidV7Generator;
import com.landfall.module.media.internal.MediaProperties;
import com.landfall.storage.ObjectInfo;
import com.landfall.storage.PresignedRequest;
import com.landfall.storage.S3StorageAdapter;
import com.landfall.storage.StorageAdapter;
import com.landfall.support.AbstractIntegrationTest;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 孤儿清理真库 + 真 MinIO 集成测试：覆盖超期 PENDING 上传会话、超期未绑定素材（含历史 attempts 切片）、
 * 有效转码租约保护、S3 删除异常保留 DB 行，以及清理与发帖绑定事务并发时的 {@code FOR UPDATE SKIP LOCKED} 隔离。
 */
@AutoConfigureMockMvc
class MediaOrphanCleanupIT extends AbstractIntegrationTest {

    private final MockMvc mockMvc;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbcTemplate;
    private final MediaOrphanCleanupService cleanupService;
    private final S3StorageAdapter storageAdapter;
    private final MediaProperties mediaProperties;
    private final TransactionTemplate transactionTemplate;
    private final HttpClient httpClient =
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final List<UUID> createdUserIds = new ArrayList<>();

    @Autowired
    MediaOrphanCleanupIT(
            MockMvc mockMvc,
            ObjectMapper objectMapper,
            JdbcTemplate jdbcTemplate,
            MediaOrphanCleanupService cleanupService,
            S3StorageAdapter storageAdapter,
            MediaProperties mediaProperties,
            PlatformTransactionManager transactionManager) {
        this.mockMvc = mockMvc;
        this.objectMapper = objectMapper;
        this.jdbcTemplate = jdbcTemplate;
        this.cleanupService = cleanupService;
        this.storageAdapter = storageAdapter;
        this.mediaProperties = mediaProperties;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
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
    void cleanup_deletesExpiredUnboundAssetsWithTheirObjectsButKeepsBoundOnes() throws Exception {
        UUID author = registerUser("cleanup_bound_");
        String token = login(accountOf(author));
        CompletedAsset orphan = completedAsset(token, "orphan.jpg");
        CompletedAsset bound = completedAsset(token, "bound.jpg");
        createPost(token, List.of(bound.assetId()));

        // 两个素材都超过保留期：只有未绑定的那个应被清理
        ageAsset(orphan.assetId(), 25);
        ageAsset(bound.assetId(), 25);

        assertEquals(1, cleanupService.cleanupExpiredOrphans());
        assertEquals(0, countAsset(orphan.assetId()));
        assertEquals(1, countAsset(bound.assetId()));
        assertTrue(storageAdapter.inspect(orphan.objectKey()).isEmpty(), "孤儿素材对象应被删除");
        assertTrue(storageAdapter.inspect(bound.objectKey()).isPresent(), "已绑定素材的对象不能被清理");
    }

    @Test
    void cleanup_keepsUnboundAssetsWithinRetentionWindow() throws Exception {
        UUID author = registerUser("cleanup_fresh_");
        String token = login(accountOf(author));

        CompletedAsset fresh = completedAsset(token, "fresh.jpg");
        ageAsset(fresh.assetId(), 1);

        assertEquals(0, cleanupService.cleanupExpiredOrphans());
        assertEquals(1, countAsset(fresh.assetId()));
        assertTrue(storageAdapter.inspect(fresh.objectKey()).isPresent());
    }

    @Test
    void cleanup_deletesExpiredPendingSessionsAndTheirUploadedObjects() throws Exception {
        UUID author = registerUser("cleanup_session_");
        String token = login(accountOf(author));
        byte[] original = jpegBytes(64);
        byte[] thumbnail = jpegBytes(32);
        JsonNode created = createUpload(
                token,
                "abandoned.jpg",
                "image/jpeg",
                original.length,
                sha256Hex(original),
                thumbnail.length,
                sha256Hex(thumbnail));
        UUID sessionId = UUID.fromString(created.at("/sessionId").asText());
        UUID targetAssetId = jdbcTemplate.queryForObject(
                "SELECT target_asset_id FROM media_upload_sessions WHERE id = ?::uuid",
                UUID.class,
                sessionId.toString());
        String objectKey = jdbcTemplate.queryForObject(
                "SELECT object_key FROM media_upload_sessions WHERE id = ?::uuid", String.class, sessionId.toString());
        String derivedKey = jdbcTemplate.queryForObject(
                "SELECT derived_key FROM media_upload_sessions WHERE id = ?::uuid", String.class, sessionId.toString());
        assertEquals(200, put(created.at("/originalUpload"), original));
        assertEquals(200, put(created.at("/derivedUpload"), thumbnail));
        assertTrue(storageAdapter.inspect(objectKey).isPresent());
        assertTrue(storageAdapter.inspect(derivedKey).isPresent());
        ageSession(sessionId, 25);

        assertEquals(1, cleanupService.cleanupExpiredOrphans());
        assertEquals(0, countSession(sessionId));
        assertEquals(0, countAsset(targetAssetId));
        assertTrue(storageAdapter.inspect(objectKey).isEmpty(), "会话原始临时对象应一并删除");
        assertTrue(storageAdapter.inspect(derivedKey).isEmpty(), "会话派生临时对象应一并删除");
    }

    @Test
    void cleanup_deletesExpiredUnboundAssetWithAttemptSlices() throws Exception {
        UUID author = registerUser("cleanup_attempt_");
        String token = login(accountOf(author));
        UUID userId = author;
        CompletedAsset video = completedVideo(token);
        jdbcTemplate.update(
                "UPDATE media_assets SET transcode_attempt = 2 WHERE id = ?::uuid",
                video.assetId().toString());
        String attempt1 = "media/" + video.assetId() + "/attempts/1/stream.ts";
        String attempt2 = "media/" + video.assetId() + "/attempts/2/stream.ts";
        String legacy = "media/" + video.assetId() + "/stream.ts";
        seedObject(attempt1, "video/mp2t", "attempt-1".getBytes());
        seedObject(attempt2, "video/mp2t", "attempt-2".getBytes());
        seedObject(legacy, "video/mp2t", "legacy".getBytes());
        ageAsset(video.assetId(), 25);
        assertNotNull(userId);

        assertEquals(1, cleanupService.cleanupExpiredOrphans());
        assertEquals(0, countAsset(video.assetId()));
        for (String key : List.of(video.objectKey(), attempt1, attempt2, legacy)) {
            assertTrue(storageAdapter.inspect(key).isEmpty(), "孤儿视频对象应删除: " + key);
        }
    }

    @Test
    void cleanup_skipsUnboundVideoHoldingValidTranscodeLease() throws Exception {
        UUID author = registerUser("cleanup_lease_");
        String token = login(accountOf(author));
        CompletedAsset video = completedVideo(token);
        jdbcTemplate.update(
                """
                UPDATE media_assets
                   SET transcode_status = 'PROCESSING',
                       transcode_attempt = 1,
                       transcode_lease_until = now() + make_interval(mins => 5)
                 WHERE id = ?::uuid
                """,
                video.assetId().toString());
        ageAsset(video.assetId(), 25);

        assertEquals(0, cleanupService.cleanupExpiredOrphans(), "持有有效转码租约的视频不得清理");
        assertEquals(1, countAsset(video.assetId()));
        assertTrue(storageAdapter.inspect(video.objectKey()).isPresent());

        // 租约过期后恢复可清理
        jdbcTemplate.update(
                "UPDATE media_assets SET transcode_lease_until = now() - make_interval(mins => 1) WHERE id = ?::uuid",
                video.assetId().toString());
        assertEquals(1, cleanupService.cleanupExpiredOrphans());
        assertEquals(0, countAsset(video.assetId()));
        assertTrue(storageAdapter.inspect(video.objectKey()).isEmpty());
    }

    @Test
    void cleanup_keepsRowsWhenS3DeleteThrowsAndRetriesNextRun() throws Exception {
        UUID author = registerUser("cleanup_s3fail_");
        String token = login(accountOf(author));
        CompletedAsset asset = completedAsset(token, "fail.jpg");
        ageAsset(asset.assetId(), 25);

        byte[] sessionOriginal = jpegBytes(32);
        JsonNode created = createUpload(
                token, "fail-session.jpg", "image/jpeg", sessionOriginal.length, sha256Hex(sessionOriginal), 0, null);
        UUID sessionId = UUID.fromString(created.at("/sessionId").asText());
        assertEquals(200, put(created.at("/originalUpload"), sessionOriginal));
        ageSession(sessionId, 25);

        StorageAdapter failingDelete = new FailingDeleteStorageAdapter(storageAdapter);
        MediaOrphanCleanupService failingService = new MediaOrphanCleanupService(
                jdbcTemplate, failingDelete, mediaProperties, transactionTemplate.getTransactionManager());

        assertEquals(0, failingService.cleanupExpiredOrphans(), "S3 删除异常不得删除任何 DB 行");
        assertEquals(1, countAsset(asset.assetId()), "S3 失败时素材行必须保留待下次重试");
        assertEquals(1, countSession(sessionId), "S3 失败时会话行必须保留待下次重试");
        assertTrue(storageAdapter.inspect(asset.objectKey()).isPresent());

        assertEquals(2, cleanupService.cleanupExpiredOrphans(), "下次清理成功后才删除两行");
        assertEquals(0, countAsset(asset.assetId()));
        assertEquals(0, countSession(sessionId));
    }

    @Test
    void cleanup_preservesSecondCandidateObjectBoundWhileFirstCandidateDeletesS3() throws Exception {
        UUID author = registerUser("cleanup_toctou_");
        String token = login(accountOf(author));
        CompletedAsset first = completedAsset(token, "first.jpg");
        CompletedAsset second = completedAsset(token, "second.jpg");
        ageAsset(first.assetId(), 26);
        ageAsset(second.assetId(), 25);

        StorageAdapter intercepting = new StorageAdapter() {
            private boolean triggered;

            @Override
            public PresignedRequest presignPut(String objectKey, String contentType, String sha256Hex) {
                return storageAdapter.presignPut(objectKey, contentType, sha256Hex);
            }

            @Override
            public PresignedRequest presignGet(String objectKey) {
                return storageAdapter.presignGet(objectKey);
            }

            @Override
            public Optional<ObjectInfo> inspect(String objectKey) {
                return storageAdapter.inspect(objectKey);
            }

            @Override
            public byte[] readHeader(String objectKey) {
                return storageAdapter.readHeader(objectKey);
            }

            @Override
            public void delete(String objectKey) {
                if (!triggered && first.objectKey().equals(objectKey)) {
                    triggered = true;
                    try {
                        createPost(token, List.of(second.assetId()));
                    } catch (Exception ex) {
                        throw new IllegalStateException("Failed to bind second asset concurrently", ex);
                    }
                }
                storageAdapter.delete(objectKey);
            }
        };
        MediaOrphanCleanupService raceService = new MediaOrphanCleanupService(
                jdbcTemplate, intercepting, mediaProperties, transactionTemplate.getTransactionManager());

        assertEquals(1, raceService.cleanupExpiredOrphans(), "只允许清理真正孤儿的 first，刚被绑定的 second 必须跳过");
        assertEquals(0, countAsset(first.assetId()));
        assertTrue(storageAdapter.inspect(first.objectKey()).isEmpty());
        assertEquals(1, countAsset(second.assetId()));
        assertTrue(storageAdapter.inspect(second.objectKey()).isPresent(), "游标已扫出但在轮到前刚被绑定的正式对象绝不能被删");
    }

    @Test
    void cleanup_skipsAssetBeingBoundInsideUncommittedPostTransaction() throws Exception {
        UUID author = registerUser("cleanup_race_");
        String token = login(accountOf(author));
        CompletedAsset aged = completedAsset(token, "race.jpg");
        UUID postId = createTextPost(token);
        ageAsset(aged.assetId(), 25);

        CountDownLatch bound = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<?> binding = pool.submit(() -> {
                transactionTemplate.executeWithoutResult(status -> {
                    jdbcTemplate.update(
                            "UPDATE media_assets SET post_id = ?::uuid, updated_at = now()"
                                    + " WHERE id = ?::uuid AND post_id IS NULL",
                            postId,
                            aged.assetId());
                    bound.countDown();
                    try {
                        assertTrue(release.await(30, TimeUnit.SECONDS), "发帖事务应等到清理完成后才提交");
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                });
            });
            assertTrue(bound.await(30, TimeUnit.SECONDS), "发帖事务应先完成绑定 UPDATE");

            // 发帖事务未提交时运行清理：FOR UPDATE SKIP LOCKED 跳过在途行，不误删也不长时间阻塞
            int deleted = cleanupService.cleanupExpiredOrphans();

            release.countDown();
            binding.get(30, TimeUnit.SECONDS);
            assertEquals(0, deleted, "清理不得删除正在被绑定中的素材");
        } finally {
            release.countDown();
            pool.shutdown();
            assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS));
        }

        // 发帖事务提交后：已绑定素材的数据库行与对象均完好保留
        assertEquals(1, countAsset(aged.assetId()));
        UUID boundPostId = jdbcTemplate.queryForObject(
                "SELECT post_id FROM media_assets WHERE id = ?::uuid",
                UUID.class,
                aged.assetId().toString());
        assertEquals(postId, boundPostId);
        assertTrue(storageAdapter.inspect(aged.objectKey()).isPresent(), "被绑定素材的对象不能被清理");
    }

    /** 走完整两步直传：申请授权 → 真实 HTTP PUT → 完成确认，返回素材 ID 与对象 Key。 */
    private CompletedAsset completedAsset(String token, String fileName) throws Exception {
        byte[] content = jpegBytes(96);
        JsonNode created = createUpload(token, fileName, "image/jpeg", content.length, sha256Hex(content), 0, null);
        UUID sessionId = UUID.fromString(created.at("/sessionId").asText());
        assertEquals(200, put(created.at("/originalUpload"), content));
        JsonNode completed = complete(token, sessionId);
        UUID assetId = UUID.fromString(completed.at("/assetId").asText());
        String objectKey = jdbcTemplate.queryForObject(
                "SELECT object_key FROM media_assets WHERE id = ?::uuid", String.class, assetId.toString());
        assertNotNull(objectKey);
        return new CompletedAsset(assetId, objectKey);
    }

    private CompletedAsset completedVideo(String token) throws Exception {
        byte[] content = validMp4Bytes(2048);
        JsonNode created = createUpload(token, "video.mp4", "video/mp4", content.length, sha256Hex(content), 0, null);
        UUID sessionId = UUID.fromString(created.at("/sessionId").asText());
        assertEquals(200, put(created.at("/originalUpload"), content));
        JsonNode completed = complete(token, sessionId);
        UUID assetId = UUID.fromString(completed.at("/assetId").asText());
        String objectKey = jdbcTemplate.queryForObject(
                "SELECT object_key FROM media_assets WHERE id = ?::uuid", String.class, assetId.toString());
        return new CompletedAsset(assetId, objectKey);
    }

    private JsonNode complete(String token, UUID sessionId) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("width", 120);
        body.put("height", 90);
        body.put("durationSeconds", 6.0);
        body.put("derivedUploaded", false);
        MvcResult result = mockMvc.perform(post("/api/v1/media/uploads/{sessionId}/complete", sessionId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(HttpHeaders.AUTHORIZATION, bearer(token))
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).at("/data");
    }

    private JsonNode createUpload(String token, String fileName, String contentType, long sizeBytes, String sha256)
            throws Exception {
        return createUpload(token, fileName, contentType, sizeBytes, sha256, 0, null);
    }

    private JsonNode createUpload(
            String token,
            String fileName,
            String contentType,
            long sizeBytes,
            String sha256,
            long derivedSize,
            String derivedSha256)
            throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("fileName", fileName);
        body.put("contentType", contentType);
        body.put("sizeBytes", sizeBytes);
        body.put("sha256", sha256);
        if (derivedSize > 0) {
            body.put("derived", Map.of("contentType", "image/jpeg", "sizeBytes", derivedSize, "sha256", derivedSha256));
        }
        MvcResult result = mockMvc.perform(post("/api/v1/media/uploads")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(HttpHeaders.AUTHORIZATION, bearer(token))
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).at("/data");
    }

    private int put(JsonNode target, byte[] content) {
        Map<String, String> headers = new LinkedHashMap<>();
        target.at("/headers")
                .fields()
                .forEachRemaining(
                        entry -> headers.put(entry.getKey(), entry.getValue().asText()));
        HttpRequest.Builder builder = HttpRequest.newBuilder(
                        URI.create(target.at("/url").asText()))
                .PUT(HttpRequest.BodyPublishers.ofByteArray(content));
        headers.forEach(builder::header);
        try {
            return httpClient
                    .send(builder.build(), HttpResponse.BodyHandlers.ofByteArray())
                    .statusCode();
        } catch (java.io.IOException ex) {
            throw new IllegalStateException("Failed to PUT presigned object", ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while PUT presigned object", ex);
        }
    }

    private void seedObject(String key, String contentType, byte[] content) {
        PresignedRequest presigned = storageAdapter.presignPut(key, contentType, sha256Hex(content));
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(presigned.url()))
                .PUT(HttpRequest.BodyPublishers.ofByteArray(content));
        presigned.headers().forEach(builder::header);
        try {
            assertEquals(
                    200,
                    httpClient
                            .send(builder.build(), HttpResponse.BodyHandlers.ofByteArray())
                            .statusCode());
        } catch (java.io.IOException ex) {
            throw new IllegalStateException("Failed to seed object " + key, ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while seeding object " + key, ex);
        }
    }

    private void createPost(String token, List<UUID> assetIds) throws Exception {
        mockMvc.perform(post("/api/v1/posts")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(HttpHeaders.AUTHORIZATION, bearer(token))
                        .content(objectMapper.writeValueAsString(Map.of(
                                "title", "素材绑定作品",
                                "content", "正文",
                                "assetIds",
                                        assetIds.stream().map(UUID::toString).toList()))))
                .andExpect(status().isOk());
    }

    /** 建一个不带素材的纯文本作品，取其 postId 供事务内直接绑定。 */
    private UUID createTextPost(String token) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/posts")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(HttpHeaders.AUTHORIZATION, bearer(token))
                        .content(objectMapper.writeValueAsString(
                                Map.of("title", "纯文本作品", "content", "正文", "visibility", "PUBLIC"))))
                .andExpect(status().isOk())
                .andReturn();
        return UUID.fromString(objectMapper
                .readTree(result.getResponse().getContentAsString())
                .at("/data/postId")
                .asText());
    }

    private void ageAsset(UUID assetId, int hours) {
        jdbcTemplate.update(
                "UPDATE media_assets SET created_at = now() - make_interval(hours => ?) WHERE id = ?::uuid",
                hours,
                assetId.toString());
    }

    private void ageSession(UUID sessionId, int hours) {
        jdbcTemplate.update(
                "UPDATE media_upload_sessions SET created_at = now() - make_interval(hours => ?) WHERE id = ?::uuid",
                hours,
                sessionId.toString());
    }

    private int countAsset(UUID assetId) {
        Integer rows = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM media_assets WHERE id = ?::uuid", Integer.class, assetId.toString());
        return rows == null ? 0 : rows;
    }

    private int countSession(UUID sessionId) {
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

    private static byte[] validMp4Bytes(int length) {
        byte[] content = new byte[Math.max(32, length)];
        new java.util.Random(42L + content.length).nextBytes(content);
        content[0] = 0;
        content[1] = 0;
        content[2] = 0;
        content[3] = 24;
        content[4] = 'f';
        content[5] = 't';
        content[6] = 'y';
        content[7] = 'p';
        return content;
    }

    private record CompletedAsset(UUID assetId, String objectKey) {}

    private static final class FailingDeleteStorageAdapter implements StorageAdapter {

        private final StorageAdapter delegate;

        private FailingDeleteStorageAdapter(StorageAdapter delegate) {
            this.delegate = delegate;
        }

        @Override
        public PresignedRequest presignPut(String objectKey, String contentType, String sha256Hex) {
            return delegate.presignPut(objectKey, contentType, sha256Hex);
        }

        @Override
        public PresignedRequest presignGet(String objectKey) {
            return delegate.presignGet(objectKey);
        }

        @Override
        public Optional<ObjectInfo> inspect(String objectKey) {
            return delegate.inspect(objectKey);
        }

        @Override
        public byte[] readHeader(String objectKey) {
            return delegate.readHeader(objectKey);
        }

        @Override
        public void delete(String objectKey) {
            throw new IllegalStateException("simulated S3 delete failure for " + objectKey);
        }
    }
}
