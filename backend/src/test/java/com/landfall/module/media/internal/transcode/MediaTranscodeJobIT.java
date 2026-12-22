package com.landfall.module.media.internal.transcode;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.landfall.common.id.UuidV7Generator;
import com.landfall.storage.ObjectInfo;
import com.landfall.storage.PresignedRequest;
import com.landfall.storage.StorageAdapter;
import com.landfall.support.AbstractIntegrationTest;
import com.landfall.support.BusinessApiFixture;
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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * 转码编排的成功 / 失败 / 世代围栏 / 15s 长轮询红线：真实 PostgreSQL 16 + 真实 MinIO。
 */
@AutoConfigureMockMvc
class MediaTranscodeJobIT extends AbstractIntegrationTest {

    private static final String WORKER_TOKEN = AbstractIntegrationTest.WORKER_TEST_TOKEN;
    private static final String JOBS_PATH = "/api/v1/internal/media/jobs";
    private static final String CLAIM_PATH = JOBS_PATH + "/claim";

    private final MockMvc mockMvc;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbcTemplate;
    private final StorageAdapter storageAdapter;
    private final MediaTranscodeCoordinator coordinator;
    private final BusinessApiFixture fixture;
    private final HttpClient httpClient =
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final List<UUID> createdAssetIds = new ArrayList<>();
    private final List<UUID> createdUserIds = new ArrayList<>();

    @Autowired
    MediaTranscodeJobIT(
            MockMvc mockMvc,
            ObjectMapper objectMapper,
            JdbcTemplate jdbcTemplate,
            StorageAdapter storageAdapter,
            MediaTranscodeCoordinator coordinator) {
        this.mockMvc = mockMvc;
        this.objectMapper = objectMapper;
        this.jdbcTemplate = jdbcTemplate;
        this.storageAdapter = storageAdapter;
        this.coordinator = coordinator;
        this.fixture = new BusinessApiFixture(mockMvc, objectMapper, jdbcTemplate);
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
            for (int attempt = 1; attempt <= 5; attempt++) {
                storageAdapter.delete(MediaTranscodeService.streamKey(assetId, attempt));
            }
            storageAdapter.delete("media/" + assetId + "/stream.ts");
            jdbcTemplate.update("DELETE FROM media_assets WHERE id = ?::uuid", assetId.toString());
        }
        for (UUID userId : createdUserIds) {
            jdbcTemplate.update("DELETE FROM media_upload_sessions WHERE uploader_id = ?", userId);
            jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", userId);
        }
        createdAssetIds.clear();
        createdUserIds.clear();
        fixture.cleanup();
    }

    @Test
    void renew_extendsCurrentGenerationAndRejectsStaleOrMissingAttempt() throws Exception {
        Seed seed = seedVideoAsset();
        JsonNode job = claimOk();
        int attempt = job.path("attempt").asInt();
        assertEquals(seed.assetId().toString(), job.path("assetId").asText());

        mockMvc.perform(post(JOBS_PATH + "/{assetId}/renew", seed.assetId())
                        .param("attempt", String.valueOf(attempt))
                        .header("X-Worker-Token", WORKER_TOKEN))
                .andExpect(status().isNoContent());

        mockMvc.perform(post(JOBS_PATH + "/{assetId}/renew", seed.assetId())
                        .param("attempt", String.valueOf(attempt + 1))
                        .header("X-Worker-Token", WORKER_TOKEN))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30114));

        mockMvc.perform(post(JOBS_PATH + "/{assetId}/renew", seed.assetId())
                        .param("attempt", "0")
                        .header("X-Worker-Token", WORKER_TOKEN))
                .andExpect(status().isBadRequest());
    }

    @Test
    void transcodeJob_happyPath_switchesToHlsAndDrainsQueue() throws Exception {
        Seed seed = seedVideoAsset();

        JsonNode job = claimOk();
        int attempt = job.at("/attempt").asInt();
        assertEquals(seed.assetId().toString(), job.at("/assetId").asText());
        assertEquals(1, attempt);
        String streamKey = MediaTranscodeService.streamKey(seed.assetId(), attempt);
        assertEquals(streamKey, job.at("/streamKey").asText());

        // 领单签发的原片地址必须真能下载（预签名 GET 生效）
        HttpResponse<byte[]> downloaded = httpGet(job.at("/sourceUrl").asText());
        assertEquals(200, downloaded.statusCode());
        assertArrayEquals(seed.sourceBytes(), downloaded.body());

        // worker 产出单文件 HLS 切片
        byte[] stream = randomBytes(4096);
        String streamDigest = sha256Hex(stream);
        JsonNode target = uploadTargetOk(seed.assetId(), attempt, streamDigest);
        assertEquals(streamKey, target.at("/key").asText());
        assertEquals(200, put(target, stream));

        completeOk(seed.assetId(), attempt, playlistText(), stream.length, streamDigest);

        Map<String, Object> row = assetRow(seed.assetId());
        assertEquals("HLS", row.get("play_mode"));
        assertEquals("READY", row.get("transcode_status"));
        assertEquals(streamKey, row.get("hls_key"));
        assertEquals(attempt, ((Number) row.get("transcode_attempt")).intValue());
        assertNull(row.get("transcode_lease_until"));
        JsonNode metadata = objectMapper.readTree((String) row.get("metadata"));
        assertTrue(metadata.path("playlist").asText().startsWith("#EXTM3U"), "m3u8 文本必须落进 metadata");
        assertEquals(1280, metadata.path("width").asInt());

        ObjectInfo stored = storageAdapter.inspect(streamKey).orElseThrow();
        assertEquals(stream.length, stored.sizeBytes());

        // 队列已空：再次领单必须 204
        mockMvc.perform(post(CLAIM_PATH).header("X-Worker-Token", WORKER_TOKEN)).andExpect(status().isNoContent());
    }

    @Test
    void failOnce_keepsRangeAndMakesJobClaimableAgainWithNextAttempt() throws Exception {
        Seed seed = seedVideoAsset();
        UUID firstClaim = UUID.fromString(claimOk().at("/assetId").asText());
        assertEquals(seed.assetId(), firstClaim);

        failOk(seed.assetId(), 1, "ffmpeg exited with code 1");

        Map<String, Object> row = assetRow(seed.assetId());
        assertEquals("RANGE", row.get("play_mode"), "失败绝不能把 play_mode 切到 HLS");
        assertEquals("FALLBACK_READY", row.get("transcode_status"));
        assertNull(row.get("hls_key"));
        assertNull(row.get("transcode_lease_until"));
        assertEquals(1, ((Number) row.get("transcode_attempt")).intValue());
        JsonNode metadata = objectMapper.readTree((String) row.get("metadata"));
        assertEquals(
                "ffmpeg exited with code 1", metadata.path("transcodeError").asText());

        // 未达上限：同一任务可被再次领取，世代号递增
        JsonNode again = claimOk();
        assertEquals(seed.assetId().toString(), again.at("/assetId").asText());
        assertEquals(2, again.at("/attempt").asInt());
        assertEquals("PROCESSING", assetRow(seed.assetId()).get("transcode_status"));
        assertEquals(2, ((Number) assetRow(seed.assetId()).get("transcode_attempt")).intValue());
    }

    @Test
    void failThreeTimes_marksFailedAndStopsBeingClaimable() throws Exception {
        Seed seed = seedVideoAsset();

        for (int attempt = 1; attempt <= 3; attempt++) {
            JsonNode claimed = claimOk();
            assertEquals(seed.assetId().toString(), claimed.at("/assetId").asText());
            assertEquals(attempt, claimed.at("/attempt").asInt());
            failOk(seed.assetId(), attempt, "attempt " + attempt + " failed");
        }

        Map<String, Object> row = assetRow(seed.assetId());
        assertEquals("FAILED", row.get("transcode_status"));
        assertEquals("RANGE", row.get("play_mode"));
        assertEquals(3, ((Number) row.get("transcode_attempt")).intValue());

        mockMvc.perform(post(CLAIM_PATH).header("X-Worker-Token", WORKER_TOKEN)).andExpect(status().isNoContent());
    }

    @Test
    void complete_rejectsStreamSizeMismatchAndKeepsProcessing() throws Exception {
        Seed seed = seedVideoAsset();
        claimOk();

        byte[] stream = randomBytes(2048);
        String digest = sha256Hex(stream);
        JsonNode target = uploadTargetOk(seed.assetId(), 1, digest);
        assertEquals(200, put(target, stream));

        mockMvc.perform(post(JOBS_PATH + "/{assetId}/complete", seed.assetId())
                        .header("X-Worker-Token", WORKER_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(completeBody(1, playlistText(), stream.length - 1, digest)))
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
                        .content(completeBody(1, playlistText(), 1024, sha256Hex(randomBytes(1024)))))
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
                        .content(completeBody(1, playlistText(), 1024, sha256Hex(randomBytes(1024)))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(30118));

        assertNotEquals("READY", assetRow(seed.assetId()).get("transcode_status"));
    }

    @Test
    void generationFence_oldWorkerLateReportsRejectedAndNewGenerationCompletesIdempotently() throws Exception {
        Seed seed = seedVideoAsset();
        JsonNode worker1Job = claimOk();
        assertEquals(1, worker1Job.at("/attempt").asInt());
        String key1 = MediaTranscodeService.streamKey(seed.assetId(), 1);
        assertEquals(key1, worker1Job.at("/streamKey").asText());

        // 回拨租约模拟 Worker 1 超时，Worker 2 重领进入下一世代
        jdbcTemplate.update(
                "UPDATE media_assets SET transcode_lease_until = now() - make_interval(mins => 1) WHERE id = ?::uuid",
                seed.assetId().toString());
        JsonNode worker2Job = claimOk();
        assertEquals(seed.assetId().toString(), worker2Job.at("/assetId").asText());
        assertEquals(2, worker2Job.at("/attempt").asInt());
        String key2 = MediaTranscodeService.streamKey(seed.assetId(), 2);
        assertEquals(key2, worker2Job.at("/streamKey").asText());
        assertNotEquals(key1, key2);

        byte[] stream = randomBytes(3072);
        String digest = sha256Hex(stream);

        // Worker 1 迟到：upload-target / complete / fail 全部 404 / 30114
        mockMvc.perform(post(JOBS_PATH + "/{assetId}/upload-target", seed.assetId())
                        .header("X-Worker-Token", WORKER_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("attempt", 1, "sha256", digest))))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30114));
        mockMvc.perform(post(JOBS_PATH + "/{assetId}/complete", seed.assetId())
                        .header("X-Worker-Token", WORKER_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(completeBody(1, playlistText(), stream.length, digest)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30114));
        mockMvc.perform(post(JOBS_PATH + "/{assetId}/fail", seed.assetId())
                        .header("X-Worker-Token", WORKER_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("attempt", 1, "reason", "late worker"))))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30114));

        Map<String, Object> stillProcessing = assetRow(seed.assetId());
        assertEquals("PROCESSING", stillProcessing.get("transcode_status"));
        assertEquals(2, ((Number) stillProcessing.get("transcode_attempt")).intValue());
        assertEquals("RANGE", stillProcessing.get("play_mode"));

        // Worker 2 正常上传并完成
        JsonNode target = uploadTargetOk(seed.assetId(), 2, digest);
        assertEquals(key2, target.at("/key").asText());
        assertEquals(200, put(target, stream));
        completeOk(seed.assetId(), 2, playlistText(), stream.length, digest);

        Map<String, Object> ready = assetRow(seed.assetId());
        assertEquals("HLS", ready.get("play_mode"));
        assertEquals("READY", ready.get("transcode_status"));
        assertEquals(key2, ready.get("hls_key"));
        assertEquals(2, ((Number) ready.get("transcode_attempt")).intValue());

        // 同世代 complete 重放幂等返回 204
        completeOk(seed.assetId(), 2, playlistText(), stream.length, digest);
        assertEquals(key2, assetRow(seed.assetId()).get("hls_key"));
    }

    @Test
    void legacyProcessingRowsWithNullLease_areReclaimedOrSweptWithoutStallingQueue() throws Exception {
        Seed reclaimable = seedVideoAsset();
        Seed exhausted = seedVideoAsset();
        jdbcTemplate.update(
                "UPDATE media_assets SET transcode_status = 'PROCESSING', transcode_attempt = 1, transcode_lease_until = NULL WHERE id = ?::uuid",
                reclaimable.assetId().toString());
        jdbcTemplate.update(
                "UPDATE media_assets SET transcode_status = 'PROCESSING', transcode_attempt = 3, transcode_lease_until = NULL WHERE id = ?::uuid",
                exhausted.assetId().toString());

        JsonNode claimed = claimOk();
        assertEquals(reclaimable.assetId().toString(), claimed.at("/assetId").asText());
        assertEquals(2, claimed.at("/attempt").asInt(), "存量无租约 PROCESSING 行必须能被重领推进到下一世代");
        assertEquals(
                "FAILED", assetRow(exhausted.assetId()).get("transcode_status"), "超限无租约 PROCESSING 行必须被清扫为 FAILED");
    }

    @Test
    void idleLongPoll_waitsAndReturns204WithExactlyOneDatabaseQuery() throws Exception {
        int waitOneQueryCount =
                countSqlMatching(sql -> sql.toLowerCase().contains("media_assets"), () -> performAsyncClaim("1", 5_000L)
                        .andExpect(status().isNoContent()));

        assertEquals(1, waitOneQueryCount, "空闲挂起 1s 全程只允许执行 1 条 claim SQL");

        int zeroWaitQueryCount =
                countSqlMatching(sql -> sql.toLowerCase().contains("media_assets"), () -> mockMvc.perform(
                                post(CLAIM_PATH).param("waitSeconds", "0").header("X-Worker-Token", WORKER_TOKEN))
                        .andExpect(status().isNoContent()));

        assertEquals(1, zeroWaitQueryCount, "waitSeconds=0 同步 204 也只执行 1 条 claim SQL");
    }

    @Test
    void longPoll_immediatelyWakesWhenNewVideoCompletesWithinOneSecond() throws Exception {
        UUID userId = registerUser();
        String token = fixture.loginUser(userId);
        byte[] mp4 = BusinessApiFixture.validMp4Bytes(2048);
        Map<String, Object> createReq = new LinkedHashMap<>();
        createReq.put("fileName", "wake.mp4");
        createReq.put("contentType", "video/mp4");
        createReq.put("sizeBytes", mp4.length);
        createReq.put("sha256", sha256Hex(mp4));
        MvcResult createResult = mockMvc.perform(post("/api/v1/media/uploads")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(HttpHeaders.AUTHORIZATION, bearer(token))
                        .content(objectMapper.writeValueAsString(createReq)))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode auth = objectMapper
                .readTree(createResult.getResponse().getContentAsString())
                .at("/data");
        UUID sessionId = UUID.fromString(auth.at("/sessionId").asText());
        JsonNode originalUpload = auth.at("/originalUpload");
        Map<String, String> uploadHeaders = new LinkedHashMap<>();
        originalUpload
                .at("/headers")
                .fields()
                .forEachRemaining(entry ->
                        uploadHeaders.put(entry.getKey(), entry.getValue().asText()));
        HttpRequest.Builder putBuilder = HttpRequest.newBuilder(
                        URI.create(originalUpload.at("/url").asText()))
                .PUT(HttpRequest.BodyPublishers.ofByteArray(mp4));
        uploadHeaders.forEach(putBuilder::header);
        assertEquals(
                200,
                httpClient
                        .send(putBuilder.build(), HttpResponse.BodyHandlers.ofByteArray())
                        .statusCode());

        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<MvcResult> waitingClaim = pool.submit(() ->
                    performAsyncClaim("15", 20_000L).andExpect(status().isOk()).andReturn());

            long parkDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (coordinator.pendingCount() == 0 && System.nanoTime() < parkDeadline) {
                Thread.sleep(10);
            }
            assertTrue(coordinator.pendingCount() > 0, "长轮询请求应已挂起等待");

            long startNanos = System.nanoTime();
            Map<String, Object> completeReq = new LinkedHashMap<>();
            completeReq.put("width", 1280);
            completeReq.put("height", 720);
            completeReq.put("durationSeconds", 6.0);
            completeReq.put("derivedUploaded", false);
            MvcResult completeResult = mockMvc.perform(post("/api/v1/media/uploads/{sessionId}/complete", sessionId)
                            .contentType(MediaType.APPLICATION_JSON)
                            .header(HttpHeaders.AUTHORIZATION, bearer(token))
                            .content(objectMapper.writeValueAsString(completeReq)))
                    .andExpect(status().isOk())
                    .andReturn();
            UUID assetId = UUID.fromString(objectMapper
                    .readTree(completeResult.getResponse().getContentAsString())
                    .at("/data/assetId")
                    .asText());
            createdAssetIds.add(assetId);

            MvcResult claimResult = waitingClaim.get(5, TimeUnit.SECONDS);
            long elapsedMillis = (System.nanoTime() - startNanos) / 1_000_000L;
            JsonNode job = objectMapper.readTree(claimResult.getResponse().getContentAsString());
            assertEquals(assetId.toString(), job.at("/assetId").asText());
            assertEquals(1, job.at("/attempt").asInt());
            assertTrue(elapsedMillis < 1000, "新视频提交后应在 <1s 内唤醒长轮询，实际耗时 " + elapsedMillis + "ms");
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(5, TimeUnit.SECONDS);
        }
    }

    private Seed seedVideoAsset() throws Exception {
        UUID userId = registerUser();
        String token = fixture.loginUser(userId);
        BusinessApiFixture.UploadedAsset uploaded = fixture.uploadVideo(token, BusinessApiFixture.validMp4Bytes(2048));
        createdAssetIds.add(uploaded.assetId());
        return new Seed(uploaded.assetId(), uploaded.bytes());
    }

    private org.springframework.test.web.servlet.ResultActions performAsyncClaim(String waitSeconds, long timeoutMillis)
            throws Exception {
        MvcResult initial = mockMvc.perform(
                        post(CLAIM_PATH).param("waitSeconds", waitSeconds).header("X-Worker-Token", WORKER_TOKEN))
                .andExpect(request().asyncStarted())
                .andReturn();
        initial.getAsyncResult(timeoutMillis);
        return mockMvc.perform(asyncDispatch(initial));
    }

    private JsonNode claimOk() throws Exception {
        MvcResult result = mockMvc.perform(post(CLAIM_PATH).header("X-Worker-Token", WORKER_TOKEN))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    private JsonNode uploadTargetOk(UUID assetId, int attempt, String digest) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("attempt", attempt);
        body.put("sha256", digest);
        MvcResult result = mockMvc.perform(post(JOBS_PATH + "/{assetId}/upload-target", assetId)
                        .header("X-Worker-Token", WORKER_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    private void completeOk(UUID assetId, int attempt, String playlist, long sizeBytes, String digest)
            throws Exception {
        mockMvc.perform(post(JOBS_PATH + "/{assetId}/complete", assetId)
                        .header("X-Worker-Token", WORKER_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(completeBody(attempt, playlist, sizeBytes, digest)))
                .andExpect(status().isNoContent());
    }

    private void failOk(UUID assetId, int attempt, String reason) throws Exception {
        mockMvc.perform(post(JOBS_PATH + "/{assetId}/fail", assetId)
                        .header("X-Worker-Token", WORKER_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("attempt", attempt, "reason", reason))))
                .andExpect(status().isNoContent());
    }

    private String completeBody(int attempt, String playlist, long sizeBytes, String digest) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("attempt", attempt);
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
                SELECT play_mode, transcode_status, hls_key, transcode_attempt, transcode_lease_until,
                       metadata::text AS metadata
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

    private static String bearer(String token) {
        assertNotNull(token);
        return "Bearer " + token;
    }

    private record Seed(UUID assetId, byte[] sourceBytes) {}
}
