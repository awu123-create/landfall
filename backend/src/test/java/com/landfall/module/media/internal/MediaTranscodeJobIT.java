package com.landfall.module.media.internal;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.landfall.common.id.UuidV7Generator;
import com.landfall.storage.ObjectInfo;
import com.landfall.storage.PresignedRequest;
import com.landfall.storage.StorageAdapter;
import com.landfall.support.AbstractIntegrationTest;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * 转码编排的成功 / 失败 / 状态机回归：真实 PostgreSQL 16 + 真实 MinIO。
 *
 * <p>模拟 worker 的完整动作顺序：领单 → 下载原片 → 上传切片 → 回报。重点验证三条红线：
 * ① 成功才切 {@code HLS + READY}；② 任何失败路径都保持 {@code play_mode = RANGE}；
 * ③ 回报是条件更新，重复或迟到的回报不会覆盖新状态。
 */
@AutoConfigureMockMvc
@TestPropertySource(
        properties = {
            "landfall.media.transcode.worker-token=it-worker-token",
            "landfall.media.transcode.timeout-minutes=5",
            "landfall.media.transcode.max-attempts=3",
            "landfall.media.transcode.max-playlist-bytes=65536"
        })
class MediaTranscodeJobIT extends AbstractIntegrationTest {

    private static final String WORKER_TOKEN = "it-worker-token";
    private static final String JOBS_PATH = "/api/v1/internal/media/jobs";
    private static final String CLAIM_PATH = JOBS_PATH + "/claim";

    private static final String INSERT_VIDEO_SQL =
            """
            INSERT INTO media_assets
                (id, uploader_id, media_type, object_key, play_mode, transcode_status,
                 metadata, uploaded_at, sort_order, created_at, updated_at)
            VALUES (?::uuid, ?::uuid, 'VIDEO', ?, 'RANGE', 'FALLBACK_READY', ?::jsonb, now(), 0, now(), now())
            """;

    private final MockMvc mockMvc;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbcTemplate;
    private final StorageAdapter storageAdapter;
    private final HttpClient httpClient =
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final List<UUID> createdAssetIds = new ArrayList<>();
    private final List<UUID> createdUserIds = new ArrayList<>();

    @Autowired
    MediaTranscodeJobIT(
            MockMvc mockMvc, ObjectMapper objectMapper, JdbcTemplate jdbcTemplate, StorageAdapter storageAdapter) {
        this.mockMvc = mockMvc;
        this.objectMapper = objectMapper;
        this.jdbcTemplate = jdbcTemplate;
        this.storageAdapter = storageAdapter;
    }

    @BeforeEach
    void neutralizeOtherPendingVideos() {
        // 临时库可能残留其他用例的待转码行，先让它们不可领取，保证 claim 一定拿到本用例的数据
        jdbcTemplate.update(
                """
                UPDATE media_assets
                   SET transcode_status = 'READY'
                 WHERE media_type = 'VIDEO'
                   AND transcode_status IN ('FALLBACK_READY', 'PROCESSING')
                """);
    }

    @AfterEach
    void cleanup() {
        for (UUID assetId : createdAssetIds) {
            storageAdapter.delete(MediaTranscodeService.streamKey(assetId));
            jdbcTemplate.update("DELETE FROM media_assets WHERE id = ?::uuid", assetId.toString());
        }
        for (UUID userId : createdUserIds) {
            jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", userId);
        }
        createdAssetIds.clear();
        createdUserIds.clear();
    }

    @Test
    void transcodeJob_happyPath_switchesToHlsAndDrainsQueue() throws Exception {
        Seed seed = seedVideoAsset();

        JsonNode job = claimOk();
        assertEquals(seed.assetId().toString(), job.at("/assetId").asText());
        assertEquals(
                MediaTranscodeService.streamKey(seed.assetId()),
                job.at("/streamKey").asText());

        // 领单签发的原片地址必须真能下载（预签名 GET 生效）
        HttpResponse<byte[]> downloaded = httpGet(job.at("/sourceUrl").asText());
        assertEquals(200, downloaded.statusCode());
        assertArrayEquals(seed.sourceBytes(), downloaded.body());

        // worker 产出单文件 HLS 切片
        byte[] stream = randomBytes(4096);
        String streamDigest = sha256Hex(stream);
        JsonNode target = uploadTargetOk(seed.assetId(), streamDigest);
        assertEquals(
                MediaTranscodeService.streamKey(seed.assetId()),
                target.at("/key").asText());
        assertEquals(200, put(target, stream));

        completeOk(seed.assetId(), playlistText(), stream.length, streamDigest);

        Map<String, Object> row = assetRow(seed.assetId());
        assertEquals("HLS", row.get("play_mode"));
        assertEquals("READY", row.get("transcode_status"));
        assertEquals(MediaTranscodeService.streamKey(seed.assetId()), row.get("hls_key"));
        JsonNode metadata = objectMapper.readTree((String) row.get("metadata"));
        assertTrue(metadata.path("playlist").asText().startsWith("#EXTM3U"), "m3u8 文本必须落进 metadata");
        assertEquals(1280, metadata.path("width").asInt());
        assertEquals(1, metadata.path("transcodeAttempts").asInt(), "领单应累加 attempts");

        ObjectInfo stored = storageAdapter
                .inspect(MediaTranscodeService.streamKey(seed.assetId()))
                .orElseThrow();
        assertEquals(stream.length, stored.sizeBytes());

        // 队列已空：再次领单必须 204
        mockMvc.perform(post(CLAIM_PATH).header("X-Worker-Token", WORKER_TOKEN)).andExpect(status().isNoContent());
    }

    @Test
    void failOnce_keepsRangeAndMakesJobClaimableAgain() throws Exception {
        Seed seed = seedVideoAsset();
        UUID firstClaim = UUID.fromString(claimOk().at("/assetId").asText());
        assertEquals(seed.assetId(), firstClaim);

        failOk(seed.assetId(), "ffmpeg exited with code 1");

        Map<String, Object> row = assetRow(seed.assetId());
        assertEquals("RANGE", row.get("play_mode"), "失败绝不能把 play_mode 切到 HLS");
        assertEquals("FALLBACK_READY", row.get("transcode_status"));
        assertNull(row.get("hls_key"));
        JsonNode metadata = objectMapper.readTree((String) row.get("metadata"));
        assertEquals(
                "ffmpeg exited with code 1", metadata.path("transcodeError").asText());
        assertEquals(1, metadata.path("transcodeAttempts").asInt());

        // 未达上限：同一任务可被再次领取
        JsonNode again = claimOk();
        assertEquals(seed.assetId().toString(), again.at("/assetId").asText());
        assertEquals("PROCESSING", assetRow(seed.assetId()).get("transcode_status"));
    }

    @Test
    void failThreeTimes_marksFailedAndStopsBeingClaimable() throws Exception {
        Seed seed = seedVideoAsset();

        for (int attempt = 1; attempt <= 3; attempt++) {
            assertEquals(seed.assetId().toString(), claimOk().at("/assetId").asText());
            failOk(seed.assetId(), "attempt " + attempt + " failed");
        }

        Map<String, Object> row = assetRow(seed.assetId());
        assertEquals("FAILED", row.get("transcode_status"));
        assertEquals("RANGE", row.get("play_mode"));

        mockMvc.perform(post(CLAIM_PATH).header("X-Worker-Token", WORKER_TOKEN)).andExpect(status().isNoContent());
    }

    @Test
    void complete_rejectsStreamSizeMismatchAndKeepsProcessing() throws Exception {
        Seed seed = seedVideoAsset();
        claimOk();

        byte[] stream = randomBytes(2048);
        String digest = sha256Hex(stream);
        JsonNode target = uploadTargetOk(seed.assetId(), digest);
        assertEquals(200, put(target, stream));

        mockMvc.perform(post(JOBS_PATH + "/{assetId}/complete", seed.assetId())
                        .header("X-Worker-Token", WORKER_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(completeBody(playlistText(), stream.length - 1, digest)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(30113));

        // 回报被拒后仍停在 PROCESSING，worker 可修正后重试
        assertEquals("PROCESSING", assetRow(seed.assetId()).get("transcode_status"));
        assertEquals("RANGE", assetRow(seed.assetId()).get("play_mode"));
    }

    @Test
    void complete_beforeStreamUploaded_reportsUploadIncomplete() throws Exception {
        Seed seed = seedVideoAsset();
        claimOk();

        mockMvc.perform(post(JOBS_PATH + "/{assetId}/complete", seed.assetId())
                        .header("X-Worker-Token", WORKER_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(completeBody(playlistText(), 1024, sha256Hex(randomBytes(1024)))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(30112));

        assertEquals("PROCESSING", assetRow(seed.assetId()).get("transcode_status"));
    }

    @Test
    void complete_withoutWorkerToken_isRejectedEvenOnWhitelistedPrefix() throws Exception {
        Seed seed = seedVideoAsset();
        claimOk();

        mockMvc.perform(post(JOBS_PATH + "/{assetId}/complete", seed.assetId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(completeBody(playlistText(), 1024, sha256Hex(randomBytes(1024)))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(30118));

        assertNotEquals("READY", assetRow(seed.assetId()).get("transcode_status"));
    }

    private Seed seedVideoAsset() throws Exception {
        UUID userId = registerUser();
        UUID assetId = UuidV7Generator.generate();
        byte[] sourceBytes = randomBytes(2048);
        String sourceKey = "media/it/" + assetId + "/original.mp4";
        assertEquals(200, put(storageAdapter.presignPut(sourceKey, "video/mp4", sha256Hex(sourceBytes)), sourceBytes));

        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("mimeType", "video/mp4");
        metadata.put("sizeBytes", sourceBytes.length);
        metadata.put("width", 1280);
        metadata.put("height", 720);
        metadata.put("durationSeconds", 12.5);
        jdbcTemplate.update(
                INSERT_VIDEO_SQL,
                assetId.toString(),
                userId.toString(),
                sourceKey,
                objectMapper.writeValueAsString(metadata));

        createdAssetIds.add(assetId);
        return new Seed(assetId, sourceKey, sourceBytes);
    }

    private JsonNode claimOk() throws Exception {
        MvcResult result = mockMvc.perform(post(CLAIM_PATH).header("X-Worker-Token", WORKER_TOKEN))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    private JsonNode uploadTargetOk(UUID assetId, String digest) throws Exception {
        MvcResult result = mockMvc.perform(post(JOBS_PATH + "/{assetId}/upload-target", assetId)
                        .header("X-Worker-Token", WORKER_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("sha256", digest))))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    private void completeOk(UUID assetId, String playlist, long sizeBytes, String digest) throws Exception {
        mockMvc.perform(post(JOBS_PATH + "/{assetId}/complete", assetId)
                        .header("X-Worker-Token", WORKER_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(completeBody(playlist, sizeBytes, digest)))
                .andExpect(status().isNoContent());
    }

    private void failOk(UUID assetId, String reason) throws Exception {
        mockMvc.perform(post(JOBS_PATH + "/{assetId}/fail", assetId)
                        .header("X-Worker-Token", WORKER_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("reason", reason))))
                .andExpect(status().isNoContent());
    }

    private String completeBody(String playlist, long sizeBytes, String digest) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("playlist", playlist);
        body.put("sizeBytes", sizeBytes);
        body.put("sha256", digest);
        body.put("durationSeconds", 6.0);
        body.put("width", 1280);
        body.put("height", 720);
        return objectMapper.writeValueAsString(body);
    }

    private Map<String, Object> assetRow(UUID assetId) {
        return jdbcTemplate.queryForMap(
                """
                SELECT play_mode, transcode_status, hls_key, metadata::text AS metadata
                  FROM media_assets
                 WHERE id = ?::uuid
                """,
                assetId.toString());
    }

    private UUID registerUser() throws Exception {
        String username = "transcode_"
                + UuidV7Generator.generate().toString().replace("-", "").substring(24);
        MvcResult result = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "username", username, "email", username + "@landfall.dev", "password", "Pass123456"))))
                .andExpect(status().isOk())
                .andReturn();
        UUID userId = UUID.fromString(objectMapper
                .readTree(result.getResponse().getContentAsString())
                .at("/data/userId")
                .asText());
        createdUserIds.add(userId);
        return userId;
    }

    private static String playlistText() {
        return """
                #EXTM3U
                #EXT-X-VERSION:6
                #EXT-X-TARGETDURATION:6
                #EXT-X-MEDIA-SEQUENCE:0
                #EXT-X-PLAYLIST-TYPE:VOD
                #EXTINF:6.0,
                #EXT-X-BYTERANGE:2048@0
                stream.ts
                #EXT-X-ENDLIST
                """;
    }

    private int put(JsonNode target, byte[] content) {
        Map<String, String> headers = new LinkedHashMap<>();
        target.at("/headers")
                .fields()
                .forEachRemaining(
                        entry -> headers.put(entry.getKey(), entry.getValue().asText()));
        PresignedRequest presigned = new PresignedRequest(
                target.at("/method").asText(),
                target.at("/url").asText(),
                headers,
                java.time.Instant.parse(target.at("/expiresAt").asText()));
        return put(presigned, content);
    }

    private int put(PresignedRequest presigned, byte[] content) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(presigned.url()))
                .PUT(HttpRequest.BodyPublishers.ofByteArray(content));
        presigned.headers().forEach(builder::header);
        try {
            return httpClient
                    .send(builder.build(), HttpResponse.BodyHandlers.ofByteArray())
                    .statusCode();
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to PUT " + presigned.url(), ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Failed to PUT " + presigned.url(), ex);
        }
    }

    private HttpResponse<byte[]> httpGet(String url) {
        try {
            return httpClient.send(
                    HttpRequest.newBuilder(URI.create(url)).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to GET " + url, ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Failed to GET " + url, ex);
        }
    }

    private static byte[] randomBytes(int size) {
        byte[] bytes = new byte[size];
        new Random(42L + size).nextBytes(bytes);
        return bytes;
    }

    private record Seed(UUID assetId, String sourceKey, byte[] sourceBytes) {}
}
