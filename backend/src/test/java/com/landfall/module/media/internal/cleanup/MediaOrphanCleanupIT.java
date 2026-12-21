package com.landfall.module.media.internal.cleanup;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.landfall.common.id.UuidV7Generator;
import com.landfall.storage.S3StorageAdapter;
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
 * 孤儿清理真库 + 真 MinIO 集成测试：同时覆盖「已完成但超期未绑定」与「半途放弃（uploaded_at IS NULL）」两类残留，
 * 以及清理与发帖绑定事务并发时的 {@code FOR UPDATE SKIP LOCKED} 隔离。
 */
@AutoConfigureMockMvc
class MediaOrphanCleanupIT extends AbstractIntegrationTest {

    private final MockMvc mockMvc;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbcTemplate;
    private final MediaOrphanCleanupService cleanupService;
    private final S3StorageAdapter storageAdapter;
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
            PlatformTransactionManager transactionManager) {
        this.mockMvc = mockMvc;
        this.objectMapper = objectMapper;
        this.jdbcTemplate = jdbcTemplate;
        this.cleanupService = cleanupService;
        this.storageAdapter = storageAdapter;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    @AfterEach
    void cleanupCreatedData() {
        for (UUID userId : createdUserIds) {
            jdbcTemplate.update("DELETE FROM posts WHERE author_id = ?", userId);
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
    void cleanup_deletesAbandonedIncompleteIntentRows() throws Exception {
        UUID author = registerUser("cleanup_intent_");
        String token = login(accountOf(author));
        // 只申请授权、从未直传确认的意向行：超期后与已完成孤儿一视同仁被清理
        byte[] content = jpegBytes(64);
        JsonNode created = createUpload(token, "abandoned.jpg", "image/jpeg", content.length, sha256Hex(content));
        UUID assetId = UUID.fromString(created.at("/assetId").asText());
        assertNull(rowUploadedAt(assetId));
        ageAsset(assetId, 25);

        assertEquals(1, cleanupService.cleanupExpiredOrphans());
        assertEquals(0, countAsset(assetId));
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
        JsonNode created = createUpload(token, fileName, "image/jpeg", content.length, sha256Hex(content));
        UUID assetId = UUID.fromString(created.at("/assetId").asText());

        Map<String, String> headers = new LinkedHashMap<>();
        created.at("/originalUpload")
                .at("/headers")
                .fields()
                .forEachRemaining(
                        entry -> headers.put(entry.getKey(), entry.getValue().asText()));
        HttpRequest.Builder builder = HttpRequest.newBuilder(
                        URI.create(created.at("/originalUpload").at("/url").asText()))
                .PUT(HttpRequest.BodyPublishers.ofByteArray(content));
        headers.forEach(builder::header);
        int status = httpClient
                .send(builder.build(), HttpResponse.BodyHandlers.ofByteArray())
                .statusCode();
        assertEquals(200, status, "预签名 PUT 应成功: " + fileName);

        mockMvc.perform(post("/api/v1/media/uploads/{assetId}/complete", assetId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(HttpHeaders.AUTHORIZATION, bearer(token))
                        .content(objectMapper.writeValueAsString(Map.of("derivedUploaded", false))))
                .andExpect(status().isOk());
        String objectKey = jdbcTemplate.queryForObject(
                "SELECT object_key FROM media_assets WHERE id = ?::uuid", String.class, assetId.toString());
        assertNotNull(objectKey);
        return new CompletedAsset(assetId, objectKey);
    }

    private JsonNode createUpload(String token, String fileName, String contentType, long sizeBytes, String sha256)
            throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("fileName", fileName);
        body.put("contentType", contentType);
        body.put("sizeBytes", sizeBytes);
        body.put("sha256", sha256);
        MvcResult result = mockMvc.perform(post("/api/v1/media/uploads")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(HttpHeaders.AUTHORIZATION, bearer(token))
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).at("/data");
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

    private int countAsset(UUID assetId) {
        Integer rows = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM media_assets WHERE id = ?::uuid", Integer.class, assetId.toString());
        return rows == null ? 0 : rows;
    }

    private Object rowUploadedAt(UUID assetId) {
        List<Object> values = jdbcTemplate.query(
                "SELECT uploaded_at FROM media_assets WHERE id = ?::uuid",
                (resultSet, rowNum) -> resultSet.getObject("uploaded_at"),
                assetId.toString());
        return values.isEmpty() ? null : values.get(0);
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

    private record CompletedAsset(UUID assetId, String objectKey) {}
}
