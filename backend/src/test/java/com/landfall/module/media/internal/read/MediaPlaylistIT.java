package com.landfall.module.media.internal.read;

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
import com.landfall.storage.StorageAdapter;
import com.landfall.support.AbstractIntegrationTest;
import com.landfall.support.BusinessApiFixture;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * 签名播放列表与详情可见性：真实 PostgreSQL 16 + 真实 MinIO。
 *
 * <p>覆盖 #139 关注的两条链路：① 详情只在有权响应里下发签名 {@code hlsUrl}，无权限 / 下架一律不下发；
 * ② 播放列表端点靠 {@code exp + sig} 防伪造，篡改或过期一律 {@code 30116}，未就绪 {@code 30115}。
 */
@AutoConfigureMockMvc
class MediaPlaylistIT extends AbstractIntegrationTest {

    private final MockMvc mockMvc;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbcTemplate;
    private final StorageAdapter storageAdapter;
    private final BusinessApiFixture fixture;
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
        this.fixture = new BusinessApiFixture(mockMvc, objectMapper, jdbcTemplate);
    }

    @AfterEach
    void cleanup() {
        for (UUID postId : createdPostIds) {
            jdbcTemplate.update("DELETE FROM posts WHERE id = ?::uuid", postId.toString());
        }
        for (UUID assetId : createdAssetIds) {
            for (int attempt = 1; attempt <= 5; attempt++) {
                storageAdapter.delete("media/" + assetId + "/attempts/" + attempt + "/stream.ts");
            }
            storageAdapter.delete("media/" + assetId + "/stream.ts");
            jdbcTemplate.update("DELETE FROM media_assets WHERE id = ?::uuid", assetId.toString());
        }
        for (UUID userId : createdUserIds) {
            jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", userId);
        }
        createdPostIds.clear();
        createdAssetIds.clear();
        createdUserIds.clear();
        fixture.cleanup();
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
    void detailAndSignedPlaylistInvalidateForTakedownAndDeletedPosts() throws Exception {
        Seeded seeded = seedVideoPost("PUBLIC");
        UUID viewer = registerUser("playlist_viewer_");
        String viewerToken = login(accountOf(viewer));
        String hlsUrl = authorDetail(seeded).at("/media/0/hlsUrl").asText();
        assertTrue(hlsUrl.contains("/index.m3u8?exp="), hlsUrl);

        // 合法签名播放列表的 Cache-Control 被钳位在 playlist TTL 内
        MvcResult okPlaylist = mockMvc.perform(get(hlsUrl))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                        .string("Cache-Control", org.hamcrest.Matchers.containsString("private")))
                .andReturn();
        int maxAge = parseMaxAge(okPlaylist.getResponse().getHeader("Cache-Control"));
        assertTrue(maxAge >= 0 && maxAge <= 600, "max-age 必须钳位到播放列表有效期，实际 " + maxAge);

        fixture.takedownPostAsAdmin(seeded.postId());
        mockMvc.perform(get("/api/v1/public/posts/{postId}", seeded.postId())
                        .header(HttpHeaders.AUTHORIZATION, bearer(viewerToken)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30001));
        // 尚在 exp 有效期内的旧签名 index.m3u8 下架后立即失效为 404 / 30115
        mockMvc.perform(get(hlsUrl))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30115));

        fixture.deletePostAsAdmin(seeded.postId());
        mockMvc.perform(get("/api/v1/public/posts/{postId}", seeded.postId())
                        .header(HttpHeaders.AUTHORIZATION, bearer(viewerToken)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30001));
        mockMvc.perform(get(hlsUrl))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30115));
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
        UUID authorId = fixture.registerUser("playlist_author_");
        createdUserIds.add(authorId);
        BusinessApiFixture.SeededVideoPost seeded = fixture.seedVideoPost(authorId, "播放列表作品", visibility, true);
        createdPostIds.add(seeded.postId());
        createdAssetIds.add(seeded.assetId());
        return new Seeded(seeded.postId(), seeded.assetId(), authorId, seeded.streamBytes());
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
        UUID userId = fixture.registerUser(prefix);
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

    private static int parseMaxAge(String cacheControl) {
        assertNotNull(cacheControl);
        java.util.regex.Matcher matcher =
                java.util.regex.Pattern.compile("max-age=(\\d+)").matcher(cacheControl);
        assertTrue(matcher.find(), "缺少 max-age: " + cacheControl);
        return Integer.parseInt(matcher.group(1));
    }

    private record Seeded(UUID postId, UUID assetId, UUID authorId, byte[] streamBytes) {}
}
