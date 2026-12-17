package com.landfall.module.social.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.landfall.common.id.UuidV7Generator;
import com.landfall.support.AbstractIntegrationTest;
import java.nio.charset.StandardCharsets;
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
import org.springframework.test.web.servlet.ResultActions;

/**
 * 社交关系边界的 HLS 视频可见性回归（#139）：
 * 详情接口只有在 HLS 就绪且访问者有权限时才下发带签名的 {@code hlsUrl}；
 * FRIENDS 作品对互关好友可见，单向关注 / 非关注者 / 任一方取关后统一 {@code 404 / 30001}，
 * 响应中不出现任何媒体地址；PRIVATE 仅作者可见；未转码完成时 {@code hlsUrl = null}。
 *
 * <p>播放列表端点只认 {@code exp + sig}（不校验登录态）：篡改 / 过期 / 缺参 {@code 30116}，
 * 素材未就绪 {@code 30115}。用例与 {@code MediaPlaylistIT} 使用相同的 worker 密钥与 TTL 配置。</p>
 */
@AutoConfigureMockMvc
@TestPropertySource(
        properties = {
            "landfall.media.transcode.worker-token=it-worker-token",
            "landfall.media.transcode.playlist-ttl-minutes=10"
        })
class SocialFriendsHlsVisibilityIT extends AbstractIntegrationTest {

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
    private final List<UUID> createdUserIds = new ArrayList<>();
    private final List<UUID> createdPostIds = new ArrayList<>();
    private final List<UUID> createdAssetIds = new ArrayList<>();

    @Autowired
    SocialFriendsHlsVisibilityIT(MockMvc mockMvc, ObjectMapper objectMapper, JdbcTemplate jdbcTemplate) {
        this.mockMvc = mockMvc;
        this.objectMapper = objectMapper;
        this.jdbcTemplate = jdbcTemplate;
    }

    @AfterEach
    void cleanup() {
        for (UUID postId : createdPostIds) {
            jdbcTemplate.update("DELETE FROM posts WHERE id = ?::uuid", postId.toString());
        }
        for (UUID assetId : createdAssetIds) {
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
    void friendsVideoHlsUrlFollowsMutualFollowStateAndPlaylistSignatureRules() throws Exception {
        UUID author = registerUser("hls_author_");
        UUID mutual = registerUser("hls_mutual_");
        UUID oneWay = registerUser("hls_oneway_");
        UUID stranger = registerUser("hls_stranger_");
        String authorToken = login(accountOf(author));
        String mutualToken = login(accountOf(mutual));
        String oneWayToken = login(accountOf(oneWay));
        String strangerToken = login(accountOf(stranger));

        // Alice <-> Bob 互关；Carol 仅单向关注 Alice；Dave 无关注关系
        follow(authorToken, mutual).andExpect(status().isOk());
        follow(mutualToken, author).andExpect(status().isOk());
        follow(oneWayToken, author).andExpect(status().isOk());

        Seeded friendsVideo = seedVideoPost(author, "FRIENDS", true);
        Seeded privateVideo = seedVideoPost(author, "PRIVATE", true);

        // 1. 互关好友看 FRIENDS 视频：详情下发带 exp/sig 的签名播放列表地址，playMode 为 HLS
        JsonNode mutualMedia = detail(mutualToken, friendsVideo.postId()).at("/media/0");
        String hlsUrl = mutualMedia.path("hlsUrl").asText();
        assertTrue(hlsUrl.startsWith("/api/v1/public/media/" + friendsVideo.assetId() + "/index.m3u8?exp="), hlsUrl);
        assertTrue(
                hlsUrl.matches(
                        "/api/v1/public/media/" + friendsVideo.assetId() + "/index\\.m3u8\\?exp=\\d+&sig=[0-9a-f]{64}"),
                hlsUrl);
        assertEquals("HLS", mutualMedia.path("playMode").asText());

        // 2. 播放列表端点只认签名：合法签名可读并改写切片地址；篡改 / 过期 / 缺参一律 404 / 30116
        mockMvc.perform(get(hlsUrl))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith("application/vnd.apple.mpegurl"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("#EXTM3U")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("X-Amz-Signature=")));
        String tampered = hlsUrl.substring(0, hlsUrl.length() - 1) + (hlsUrl.endsWith("a") ? "b" : "a");
        mockMvc.perform(get(tampered))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30116));
        long expiredAt = Instant.now().getEpochSecond() - 60;
        mockMvc.perform(get(hlsUrl.replaceAll("exp=\\d+", "exp=" + expiredAt)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30116));
        mockMvc.perform(get(hlsUrl.substring(0, hlsUrl.indexOf('?'))))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30116));

        // 3. 单向关注与非关注者：详情 404 / 30001，响应不含任何媒体地址（含已签发的 hlsUrl 片段）
        assertDetailDenied(oneWayToken, friendsVideo.postId());
        assertDetailDenied(strangerToken, friendsVideo.postId());

        // 4. Bob 取关 Alice：互关解除后 FRIENDS 视频详情立即 404 / 30001；回关立即恢复签发
        unfollow(mutualToken, author).andExpect(status().isOk());
        assertDetailDenied(mutualToken, friendsVideo.postId());
        follow(mutualToken, author).andExpect(status().isOk());
        String hlsUrlAfterRefollow =
                detail(mutualToken, friendsVideo.postId()).at("/media/0/hlsUrl").asText();
        assertTrue(
                hlsUrlAfterRefollow.startsWith("/api/v1/public/media/" + friendsVideo.assetId() + "/index.m3u8?exp="),
                hlsUrlAfterRefollow);

        // 5. 作者侧取关同样打破互关：可见性只看双向关系，不区分谁先取关
        unfollow(authorToken, mutual).andExpect(status().isOk());
        assertDetailDenied(mutualToken, friendsVideo.postId());

        // 6. PRIVATE 视频仅作者可拿到签名地址；互关/非互关一律 404 / 30001
        String authorPrivateHlsUrl =
                detail(authorToken, privateVideo.postId()).at("/media/0/hlsUrl").asText();
        assertTrue(
                authorPrivateHlsUrl.startsWith("/api/v1/public/media/" + privateVideo.assetId() + "/index.m3u8?exp="),
                authorPrivateHlsUrl);
        assertDetailDenied(mutualToken, privateVideo.postId());
        assertDetailDenied(oneWayToken, privateVideo.postId());
    }

    @Test
    void notReadyHlsFallsBackToRangeAndStatusChangesHideMedia() throws Exception {
        UUID author = registerUser("hls2_author_");
        UUID mutual = registerUser("hls2_mutual_");
        String authorToken = login(accountOf(author));
        String mutualToken = login(accountOf(mutual));
        follow(authorToken, mutual).andExpect(status().isOk());
        follow(mutualToken, author).andExpect(status().isOk());

        // 1. 未转码完成的 FRIENDS 视频：互关好友仍能看详情，但 hlsUrl 为 null 且保持 RANGE 可播
        Seeded notReady = seedVideoPost(author, "FRIENDS", false);
        JsonNode notReadyMedia = detail(mutualToken, notReady.postId()).at("/media/0");
        assertTrue(notReadyMedia.path("hlsUrl").isNull(), "未转码完成的素材不得下发 hlsUrl");
        assertEquals("RANGE", notReadyMedia.path("playMode").asText());

        // 2. 已就绪的视频在素材退回 RANGE 后：旧签名播放列表返回 404 / 30115
        Seeded ready = seedVideoPost(author, "FRIENDS", true);
        String readyHlsUrl =
                detail(mutualToken, ready.postId()).at("/media/0/hlsUrl").asText();
        jdbcTemplate.update(
                "UPDATE media_assets SET play_mode = 'RANGE', hls_key = NULL WHERE id = ?::uuid",
                ready.assetId().toString());
        mockMvc.perform(get(readyHlsUrl))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30115));

        // 3. TAKEDOWN / DELETED 的好友视频：对互关好友也不下发媒体地址
        Seeded moderated = seedVideoPost(author, "FRIENDS", true);
        jdbcTemplate.update(
                "UPDATE posts SET status = 'TAKEDOWN' WHERE id = ?::uuid",
                moderated.postId().toString());
        assertDetailDenied(mutualToken, moderated.postId());
        jdbcTemplate.update(
                "UPDATE posts SET status = 'DELETED' WHERE id = ?::uuid",
                moderated.postId().toString());
        assertDetailDenied(mutualToken, moderated.postId());
    }

    /** 详情被拒时必须是统一的 404 / 30001，且响应里不得出现任何媒体地址或签名片段。 */
    private void assertDetailDenied(String token, UUID postId) throws Exception {
        MvcResult result = mockMvc.perform(
                        get("/api/v1/public/posts/{postId}", postId).header(HttpHeaders.AUTHORIZATION, bearer(token)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30001))
                .andReturn();
        String body = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        for (String forbidden : List.of("index.m3u8", "hlsUrl", "rawUrl", "X-Amz-Signature", "X-Amz-Credential")) {
            assertFalse(body.contains(forbidden), "无权详情的响应不得泄露 " + forbidden + ": " + body);
        }
    }

    private JsonNode detail(String token, UUID postId) throws Exception {
        MvcResult result = mockMvc.perform(
                        get("/api/v1/public/posts/{postId}", postId).header(HttpHeaders.AUTHORIZATION, bearer(token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).at("/data");
    }

    /** 直接在库内种一条视频作品与素材：hlsReady 时写入 HLS 就绪三件套，否则保持 RANGE 回退可播。 */
    private Seeded seedVideoPost(UUID authorId, String visibility, boolean hlsReady) throws Exception {
        UUID postId = UuidV7Generator.generate();
        UUID assetId = UuidV7Generator.generate();
        jdbcTemplate.update(
                """
                INSERT INTO posts (id, author_id, title, content, post_type, visibility, status, audit_status,
                                   created_at, updated_at)
                VALUES (?::uuid, ?::uuid, '互关好友视频', '视频正文', 'VIDEO', ?, 'PUBLISHED', 'AI_PASSED',
                        now(), now())
                """,
                postId.toString(),
                authorId.toString(),
                visibility);

        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("mimeType", "video/mp4");
        metadata.put("sizeBytes", 8192);
        metadata.put("durationSeconds", 6.0);
        metadata.put("width", 1280);
        metadata.put("height", 720);
        String objectKey = "media/it/" + assetId + "/original.mp4";
        if (hlsReady) {
            metadata.put("playlist", PLAYLIST);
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
                    objectKey,
                    "media/" + assetId + "/stream.ts",
                    objectMapper.writeValueAsString(metadata));
        } else {
            jdbcTemplate.update(
                    """
                    INSERT INTO media_assets
                        (id, uploader_id, post_id, media_type, object_key, hls_key, play_mode, transcode_status,
                         metadata, uploaded_at, sort_order, created_at, updated_at)
                    VALUES (?::uuid, ?::uuid, ?::uuid, 'VIDEO', ?, NULL, 'RANGE', 'FALLBACK_READY', ?::jsonb,
                            now(), 0, now(), now())
                    """,
                    assetId.toString(),
                    authorId.toString(),
                    postId.toString(),
                    objectKey,
                    objectMapper.writeValueAsString(metadata));
        }

        createdPostIds.add(postId);
        createdAssetIds.add(assetId);
        return new Seeded(postId, assetId);
    }

    private ResultActions follow(String token, UUID targetUserId) throws Exception {
        return mockMvc.perform(
                post("/api/v1/users/{userId}/follow", targetUserId).header(HttpHeaders.AUTHORIZATION, bearer(token)));
    }

    private ResultActions unfollow(String token, UUID targetUserId) throws Exception {
        return mockMvc.perform(
                delete("/api/v1/users/{userId}/follow", targetUserId).header(HttpHeaders.AUTHORIZATION, bearer(token)));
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

    private record Seeded(UUID postId, UUID assetId) {}
}
