package com.landfall.module.media.internal;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.landfall.common.id.UuidV7Generator;
import com.landfall.storage.PresignedRequest;
import com.landfall.storage.StorageAdapter;
import com.landfall.support.AbstractIntegrationTest;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * 签名播放列表与详情可见性：真实 PostgreSQL 16 + 真实 MinIO。
 *
 * <p>覆盖 #139 关注的两条链路：① 详情只在有权响应里下发签名 {@code hlsUrl}，无权限 / 下架一律不下发；
 * ② 播放列表端点靠 {@code exp + sig} 防伪造，篡改或过期一律 {@code 30116}，未就绪 {@code 30115}。
 */
@AutoConfigureMockMvc
@TestPropertySource(
        properties = {
            "landfall.media.transcode.worker-token=it-worker-token",
            "landfall.media.transcode.playlist-ttl-minutes=10"
        })
class MediaPlaylistIT extends AbstractIntegrationTest {

    private static final String PLAYLIST =
            """
            #EXTM3U
            #EXT-X-VERSION:6
            #EXT-X-TARGETDURATION:6
            #EXT-X-PLAYLIST-TYPE:VOD
            #EXTINF:6.0,
            #EXT-X-BYTERANGE:4096@0
            stream.ts
            #EXT-X-ENDLIST
            """;

    private final MockMvc mockMvc;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbcTemplate;
    private final StorageAdapter storageAdapter;
    private final HttpClient httpClient =
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final List<UUID> createdPostIds = new ArrayList<>();
    private final List<UUID> createdAssetIds = new ArrayList<>();
    private final List<UUID> createdUserIds = new ArrayList<>();

    @Autowired
    MediaPlaylistIT(
            MockMvc mockMvc, ObjectMapper objectMapper, JdbcTemplate jdbcTemplate, StorageAdapter storageAdapter) {
        this.mockMvc = mockMvc;
        this.objectMapper = objectMapper;
        this.jdbcTemplate = jdbcTemplate;
        this.storageAdapter = storageAdapter;
    }

    @AfterEach
    void cleanup() {
        for (UUID postId : createdPostIds) {
            jdbcTemplate.update("DELETE FROM posts WHERE id = ?::uuid", postId.toString());
        }
        for (UUID assetId : createdAssetIds) {
            storageAdapter.delete(MediaTranscodeService.streamKey(assetId));
            jdbcTemplate.update("DELETE FROM media_assets WHERE id = ?::uuid", assetId.toString());
        }
        for (UUID userId : createdUserIds) {
            jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", userId);
        }
        createdPostIds.clear();
        createdAssetIds.clear();
        createdUserIds.clear();
    }

    @Test
    void detailReturnsSignedPlaylistThatServesRewrittenM3u8() throws Exception {
        Seeded seeded = seedVideoPost("PRIVATE");

        String hlsUrl = authorDetail(seeded).at("/media/0/hlsUrl").asText();
        assertTrue(
                hlsUrl.startsWith("/api/v1/public/media/" + seeded.assetId() + "/index.m3u8?exp="),
                "详情必须下发签名播放列表地址，实际: " + hlsUrl);

        MvcResult playlist = mockMvc.perform(get(hlsUrl))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith("application/vnd.apple.mpegurl"))
                .andReturn();
        String body = playlist.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertTrue(body.contains("#EXTM3U"));
        assertTrue(body.contains("X-Amz-Signature="), "切片 URI 必须被改写为预签名地址，实际: " + body);
        assertTrue(body.contains("BYTERANGE"), "除 URI 外的行必须原样保留");

        // 改写后的地址真能取到切片字节
        String rewritten =
                body.lines().filter(line -> line.startsWith("http")).findFirst().orElseThrow();
        HttpResponse<byte[]> stream = httpGet(rewritten);
        assertEquals(200, stream.statusCode());
        assertArrayEquals(seeded.streamBytes(), stream.body());
    }

    @Test
    void playlist_rejectsTamperedOrExpiredSignature() throws Exception {
        Seeded seeded = seedVideoPost("PRIVATE");
        String hlsUrl = authorDetail(seeded).at("/media/0/hlsUrl").asText();

        String tampered = hlsUrl.substring(0, hlsUrl.length() - 1) + (hlsUrl.endsWith("a") ? "b" : "a");
        mockMvc.perform(get(tampered))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30116));

        long expiredAt = Instant.now().getEpochSecond() - 60;
        String expired = hlsUrl.replaceAll("exp=\\d+", "exp=" + expiredAt);
        mockMvc.perform(get(expired))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30116));

        // 去掉签名参数同样拒绝
        mockMvc.perform(get(hlsUrl.substring(0, hlsUrl.indexOf('?'))))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30116));
    }

    @Test
    void playlist_returns30115WhenTranscodeIsNotReady() throws Exception {
        Seeded seeded = seedVideoPost("PRIVATE");
        String hlsUrl = authorDetail(seeded).at("/media/0/hlsUrl").asText();

        // 模拟回退到 HTTP Range 播放：HLS 约束要求 hls_key 置空
        jdbcTemplate.update(
                "UPDATE media_assets SET play_mode = 'RANGE', hls_key = NULL WHERE id = ?::uuid",
                seeded.assetId().toString());

        mockMvc.perform(get(hlsUrl))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30115));
    }

    @Test
    void detailHidesHlsUrlFromUnauthorizedViewers() throws Exception {
        Seeded seeded = seedVideoPost("PRIVATE");
        UUID other = registerUser("playlist_other_");

        mockMvc.perform(get("/api/v1/public/posts/{postId}", seeded.postId()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30001));

        mockMvc.perform(get("/api/v1/public/posts/{postId}", seeded.postId())
                        .header(HttpHeaders.AUTHORIZATION, bearer(login(accountOf(other)))))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30001));
    }

    @Test
    void detailHidesHlsUrlForTakedownAndDeletedPosts() throws Exception {
        Seeded seeded = seedVideoPost("PUBLIC");
        UUID viewer = registerUser("playlist_viewer_");
        String viewerToken = login(accountOf(viewer));

        jdbcTemplate.update(
                "UPDATE posts SET status = 'TAKEDOWN' WHERE id = ?::uuid",
                seeded.postId().toString());
        mockMvc.perform(get("/api/v1/public/posts/{postId}", seeded.postId())
                        .header(HttpHeaders.AUTHORIZATION, bearer(viewerToken)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30001));

        jdbcTemplate.update(
                "UPDATE posts SET status = 'DELETED' WHERE id = ?::uuid",
                seeded.postId().toString());
        mockMvc.perform(get("/api/v1/public/posts/{postId}", seeded.postId())
                        .header(HttpHeaders.AUTHORIZATION, bearer(viewerToken)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30001));
    }

    @Test
    void rangeVideo_detailExposesNoHlsUrl() throws Exception {
        Seeded seeded = seedVideoPost("PUBLIC");
        jdbcTemplate.update(
                "UPDATE media_assets SET play_mode = 'RANGE', hls_key = NULL WHERE id = ?::uuid",
                seeded.assetId().toString());

        JsonNode media = authorDetail(seeded).at("/media/0");
        assertTrue(media.path("hlsUrl").isNull(), "未转码的视频不得下发 hlsUrl");
        assertEquals("RANGE", media.path("playMode").asText());
    }

    private JsonNode authorDetail(Seeded seeded) throws Exception {
        MvcResult result = mockMvc.perform(get("/api/v1/public/posts/{postId}", seeded.postId())
                        .header(HttpHeaders.AUTHORIZATION, bearer(login(accountOf(seeded.authorId())))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).at("/data");
    }

    private Seeded seedVideoPost(String visibility) throws Exception {
        UUID authorId = registerUser("playlist_author_");
        UUID postId = UuidV7Generator.generate();
        UUID assetId = UuidV7Generator.generate();
        byte[] streamBytes = new byte[4096];
        new java.util.Random(7L).nextBytes(streamBytes);

        // 先上传切片对象，保证改写后的预签名地址能真取到
        PresignedRequest target = storageAdapter.presignPut(
                MediaTranscodeService.streamKey(assetId), "video/mp2t", sha256Hex(streamBytes));
        assertEquals(200, put(target, streamBytes));

        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("mimeType", "video/mp4");
        metadata.put("sizeBytes", 8192);
        metadata.put("playlist", PLAYLIST);
        metadata.put("durationSeconds", 6.0);
        metadata.put("width", 1280);
        metadata.put("height", 720);

        jdbcTemplate.update(
                """
                INSERT INTO posts (id, author_id, title, content, post_type, visibility, status, audit_status,
                                   created_at, updated_at)
                VALUES (?::uuid, ?::uuid, '播放列表作品', '视频正文', 'VIDEO', ?, 'PUBLISHED', 'AI_PASSED',
                        now(), now())
                """,
                postId.toString(),
                authorId.toString(),
                visibility);
        jdbcTemplate.update(
                """
                INSERT INTO media_assets
                    (id, uploader_id, post_id, media_type, object_key, hls_key, play_mode, transcode_status,
                     metadata, uploaded_at, sort_order, created_at, updated_at)
                VALUES (?::uuid, ?::uuid, ?::uuid, 'VIDEO', ?, ?, 'HLS', 'READY', ?::jsonb, now(), 0, now(), now())
                """,
                assetId.toString(),
                authorId.toString(),
                postId.toString(),
                "media/it/" + assetId + "/original.mp4",
                MediaTranscodeService.streamKey(assetId),
                objectMapper.writeValueAsString(metadata));

        createdPostIds.add(postId);
        createdAssetIds.add(assetId);
        return new Seeded(postId, assetId, authorId, streamBytes);
    }

    private int put(PresignedRequest presigned, byte[] content) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(presigned.url()))
                .PUT(HttpRequest.BodyPublishers.ofByteArray(content));
        presigned.headers().forEach(builder::header);
        try {
            return httpClient
                    .send(builder.build(), HttpResponse.BodyHandlers.ofByteArray())
                    .statusCode();
        } catch (java.io.IOException ex) {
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
        } catch (java.io.IOException ex) {
            throw new IllegalStateException("Failed to GET " + url, ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Failed to GET " + url, ex);
        }
    }

    private UUID registerUser(String prefix) throws Exception {
        String username =
                prefix + UuidV7Generator.generate().toString().replace("-", "").substring(24);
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
        assertNotNull(token);
        return "Bearer " + token;
    }

    private record Seeded(UUID postId, UUID assetId, UUID authorId, byte[] streamBytes) {}
}
