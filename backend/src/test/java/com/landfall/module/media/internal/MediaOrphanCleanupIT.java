package com.landfall.module.media.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.landfall.common.id.UuidV7Generator;
import com.landfall.storage.StorageProperties;
import com.landfall.support.AbstractIntegrationTest;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@AutoConfigureMockMvc
class MediaOrphanCleanupIT extends AbstractIntegrationTest {

    private final MockMvc mockMvc;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbcTemplate;
    private final MediaOrphanCleanupService cleanupService;
    private final StorageProperties storageProperties;
    private final TransactionTemplate transactionTemplate;
    private final List<UUID> createdUserIds = new ArrayList<>();

    @Autowired
    MediaOrphanCleanupIT(
            MockMvc mockMvc,
            ObjectMapper objectMapper,
            JdbcTemplate jdbcTemplate,
            MediaOrphanCleanupService cleanupService,
            StorageProperties storageProperties,
            PlatformTransactionManager transactionManager) {
        this.mockMvc = mockMvc;
        this.objectMapper = objectMapper;
        this.jdbcTemplate = jdbcTemplate;
        this.cleanupService = cleanupService;
        this.storageProperties = storageProperties;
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
    void cleanup_deletesExpiredUnboundAssetsWithTheirFilesButKeepsBoundOnes() throws Exception {
        UUID author = registerUser("cleanup_bound_");
        String token = login(accountOf(author));

        UploadedAsset orphan = upload(token, "orphan.jpg");
        UploadedAsset bound = upload(token, "bound.jpg");
        createPost(token, List.of(bound.assetId()));

        // 两张素材都超过保留期：只有未绑定的那张应被清理
        ageAsset(orphan.assetId(), 25);
        ageAsset(bound.assetId(), 25);

        int deleted = cleanupService.cleanupExpiredOrphans();

        assertEquals(1, deleted);
        assertEquals(0, countAsset(orphan.assetId()));
        assertEquals(1, countAsset(bound.assetId()));
        assertFalse(Files.exists(fileOf(orphan.rawUrl())), "孤儿素材原图应被删除");
        assertFalse(Files.exists(fileOf(orphan.thumbUrl())), "孤儿素材缩略图应被删除");
        assertTrue(Files.exists(fileOf(bound.rawUrl())), "已绑定素材的文件不能被清理");
    }

    @Test
    void cleanup_keepsUnboundAssetsWithinRetentionWindow() throws Exception {
        UUID author = registerUser("cleanup_fresh_");
        String token = login(accountOf(author));

        UploadedAsset fresh = upload(token, "fresh.jpg");
        ageAsset(fresh.assetId(), 1);

        assertEquals(0, cleanupService.cleanupExpiredOrphans());
        assertEquals(1, countAsset(fresh.assetId()));
        assertTrue(Files.exists(fileOf(fresh.rawUrl())));
    }

    @Test
    void cleanup_skipsAssetBeingBoundInsideUncommittedPostTransaction() throws Exception {
        UUID author = registerUser("cleanup_race_");
        String token = login(accountOf(author));
        UploadedAsset aged = upload(token, "race.jpg");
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

        // 发帖事务提交后：已绑定素材的数据库行与磁盘文件均完好保留
        assertEquals(1, countAsset(aged.assetId()));
        UUID boundPostId = jdbcTemplate.queryForObject(
                "SELECT post_id FROM media_assets WHERE id = ?::uuid",
                UUID.class,
                aged.assetId().toString());
        assertEquals(postId, boundPostId);
        assertTrue(Files.exists(fileOf(aged.rawUrl())), "被绑定素材的原图不能被清理");
        assertTrue(Files.exists(fileOf(aged.thumbUrl())), "被绑定素材的缩略图不能被清理");
    }

    private UploadedAsset upload(String token, String fileName) throws Exception {
        MockMultipartFile file = new MockMultipartFile("file", fileName, "image/jpeg", jpegBytes());
        MvcResult result = mockMvc.perform(
                        multipart("/api/v1/media/upload").file(file).header(HttpHeaders.AUTHORIZATION, bearer(token)))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode data =
                objectMapper.readTree(result.getResponse().getContentAsString()).at("/data");
        return new UploadedAsset(
                UUID.fromString(data.at("/assetId").asText()),
                data.at("/rawUrl").asText(),
                data.at("/thumbUrl").asText());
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

    private Path fileOf(String url) {
        assertNotNull(url, "素材 URL 不应为空");
        return storageProperties
                .localPath()
                .toAbsolutePath()
                .normalize()
                .resolve(url.replaceFirst("^/", ""))
                .normalize();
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

    private static byte[] jpegBytes() throws Exception {
        BufferedImage image = new BufferedImage(64, 48, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        ImageIO.write(image, "jpg", buffer);
        return buffer.toByteArray();
    }

    private static String bearer(String token) {
        return "Bearer " + token;
    }

    private static String suffix() {
        return UuidV7Generator.generate().toString().replace("-", "").substring(24);
    }

    private record UploadedAsset(UUID assetId, String rawUrl, String thumbUrl) {}
}
