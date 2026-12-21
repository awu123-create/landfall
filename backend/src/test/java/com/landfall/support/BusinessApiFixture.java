package com.landfall.support;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.landfall.common.activity.ActivityAction;
import com.landfall.common.activity.ActivityLogRecorder;
import com.landfall.common.id.UuidV7Generator;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * 集成测试真实业务接口夹具：所有用户、角色赋权、两步预签名媒体直传、内部转码编排、作品发布/编辑/治理与互动举报
 * 均经真实 {@link MockMvc} HTTP 入口与真实 MinIO 预签名 PUT 构造，仅提供建行后调整 {@code created_at} 的时间回拨辅助。
 */
public final class BusinessApiFixture {

    public static final String ADMIN_USERNAME = "admin";
    // detect-secrets Secret Keyword 误报：仅本地集成测试默认超级管理员与普通用户口令，非真实密钥。
    public static final String ADMIN_PASSWORD = "Admin123456"; // pragma: allowlist secret
    public static final String MEMBER_PASSWORD = "Pass123456"; // pragma: allowlist secret
    public static final String WORKER_TOKEN = AbstractIntegrationTest.WORKER_TEST_TOKEN;

    public static final String DEFAULT_HLS_PLAYLIST =
            """
            #EXTM3U
            #EXT-X-VERSION:6
            #EXT-X-TARGETDURATION:6
            #EXT-X-MEDIA-SEQUENCE:0
            #EXT-X-PLAYLIST-TYPE:VOD
            #EXTINF:6.0,
            #EXT-X-BYTERANGE:4096@0
            stream.ts
            #EXT-X-ENDLIST
            """;

    private static final String INTERNAL_JOBS_PATH = "/api/v1/internal/media/jobs";

    private final MockMvc mockMvc;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbcTemplate;
    private final ActivityLogRecorder activityLogRecorder;
    private final HttpClient httpClient =
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    private final Set<UUID> createdUserIds = new LinkedHashSet<>();
    private final Set<UUID> createdRoleIds = new LinkedHashSet<>();
    private final Set<UUID> createdPostIds = new LinkedHashSet<>();
    private final Set<UUID> createdAssetIds = new LinkedHashSet<>();
    private final Set<UUID> createdSessionIds = new LinkedHashSet<>();
    private final Set<UUID> createdTagIds = new LinkedHashSet<>();

    public BusinessApiFixture(MockMvc mockMvc, ObjectMapper objectMapper, JdbcTemplate jdbcTemplate) {
        this(mockMvc, objectMapper, jdbcTemplate, null);
    }

    public BusinessApiFixture(
            MockMvc mockMvc,
            ObjectMapper objectMapper,
            JdbcTemplate jdbcTemplate,
            ActivityLogRecorder activityLogRecorder) {
        this.mockMvc = Objects.requireNonNull(mockMvc, "mockMvc must not be null");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate must not be null");
        this.activityLogRecorder = activityLogRecorder;
    }

    public static String suffix() {
        return UuidV7Generator.generate().toString().replace("-", "").substring(24);
    }

    public static String bearer(String token) {
        return "Bearer " + Objects.requireNonNull(token, "token must not be null");
    }

    public Set<UUID> createdUserIds() {
        return createdUserIds;
    }

    public Set<UUID> createdRoleIds() {
        return createdRoleIds;
    }

    public Set<UUID> createdPostIds() {
        return createdPostIds;
    }

    public Set<UUID> createdAssetIds() {
        return createdAssetIds;
    }

    public Set<UUID> createdSessionIds() {
        return createdSessionIds;
    }

    public Set<UUID> createdTagIds() {
        return createdTagIds;
    }

    /** 按外键依赖序幂等清理本夹具记录的测试作品、媒体素材、用户、自定义角色与无引用标签。 */
    public void cleanup() {
        for (UUID postId : createdPostIds) {
            jdbcTemplate.update("DELETE FROM posts WHERE id = ?", postId);
        }
        createdPostIds.clear();
        for (UUID assetId : createdAssetIds) {
            jdbcTemplate.update("DELETE FROM media_assets WHERE id = ?", assetId);
        }
        createdAssetIds.clear();
        for (UUID sessionId : createdSessionIds) {
            jdbcTemplate.update("DELETE FROM media_upload_sessions WHERE id = ?", sessionId);
        }
        createdSessionIds.clear();
        AbstractIntegrationTest.deleteUsersCascade(jdbcTemplate, createdUserIds);
        createdUserIds.clear();
        for (UUID roleId : createdRoleIds) {
            jdbcTemplate.update("DELETE FROM sys_role WHERE id = ? AND is_builtin = false", roleId);
        }
        createdRoleIds.clear();
        for (UUID tagId : createdTagIds) {
            jdbcTemplate.update(
                    "DELETE FROM tags WHERE id = ? AND NOT EXISTS (SELECT 1 FROM post_tags WHERE tag_id = ?)",
                    tagId,
                    tagId);
        }
        createdTagIds.clear();
    }

    // ==================== 用户注册与会话登录 ====================

    public UUID registerUser(String usernamePrefix) throws Exception {
        return registerUser(usernamePrefix, null);
    }

    public UUID registerUser(String usernamePrefix, String nickname) throws Exception {
        String username = usernamePrefix + suffix();
        return registerUserExact(username, username + "@landfall.dev", nickname);
    }

    public UUID registerUserExact(String username, String email, String nickname) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("username", username);
        body.put("email", email);
        body.put("password", MEMBER_PASSWORD);
        if (nickname != null) {
            body.put("nickname", nickname);
        }
        JsonNode data = performOkData(null, post("/api/v1/auth/register"), body);
        UUID userId = UUID.fromString(data.path("userId").asText());
        createdUserIds.add(userId);
        return userId;
    }

    public TestAccount registerAndLogin(String usernamePrefix) throws Exception {
        return registerAndLogin(usernamePrefix, null);
    }

    public TestAccount registerAndLogin(String usernamePrefix, String nickname) throws Exception {
        String username = usernamePrefix + suffix();
        String email = username + "@landfall.dev";
        UUID userId = registerUserExact(username, email, nickname);
        String token = login(username, MEMBER_PASSWORD);
        return new TestAccount(userId, username, email, token);
    }

    public String login(String account) throws Exception {
        return login(account, MEMBER_PASSWORD);
    }

    public String login(String account, String password) throws Exception {
        JsonNode data =
                performOkData(null, post("/api/v1/auth/login"), Map.of("account", account, "password", password));
        return data.path("token").asText();
    }

    public String loginUser(UUID userId) throws Exception {
        return login(usernameOf(userId), MEMBER_PASSWORD);
    }

    public String loginAdmin() throws Exception {
        return login(ADMIN_USERNAME, ADMIN_PASSWORD);
    }

    public String usernameOf(UUID userId) {
        return jdbcTemplate.queryForObject("SELECT username FROM sys_user WHERE id = ?", String.class, userId);
    }

    public String nicknameOf(UUID userId) {
        return jdbcTemplate.queryForObject("SELECT nickname FROM sys_user WHERE id = ?", String.class, userId);
    }

    // ==================== 管理后台 RBAC 建角色与赋权 ====================

    public Map<String, UUID> permissionIdsByCode() throws Exception {
        String adminToken = loginAdmin();
        JsonNode tree = performOkData(adminToken, get("/api/v1/admin/permissions/tree"), null);
        Map<String, UUID> result = new LinkedHashMap<>();
        collectPermissionNodes(tree, result);
        return result;
    }

    public UUID roleIdByCode(String roleCode) throws Exception {
        String adminToken = loginAdmin();
        JsonNode roles = performOkData(adminToken, get("/api/v1/admin/roles"), null);
        for (JsonNode role : roles) {
            if (roleCode.equals(role.path("code").asText())) {
                return UUID.fromString(role.path("roleId").asText());
            }
        }
        throw new IllegalArgumentException("Unknown role code: " + roleCode);
    }

    public UUID createRole(String code, Collection<String> permissionCodes) throws Exception {
        return createRole(code, code, "测试角色", permissionCodes);
    }

    public UUID createRole(String code, String name, String description, Collection<String> permissionCodes)
            throws Exception {
        String adminToken = loginAdmin();
        JsonNode created = performOkData(
                adminToken,
                post("/api/v1/admin/roles"),
                Map.of("code", code, "name", name, "description", description == null ? "" : description));
        UUID roleId = UUID.fromString(created.path("roleId").asText());
        createdRoleIds.add(roleId);
        if (permissionCodes != null && !permissionCodes.isEmpty()) {
            replaceRolePermissions(adminToken, roleId, permissionCodes);
        }
        return roleId;
    }

    public void replaceRolePermissions(UUID roleId, Collection<String> permissionCodes) throws Exception {
        replaceRolePermissions(loginAdmin(), roleId, permissionCodes);
    }

    private void replaceRolePermissions(String adminToken, UUID roleId, Collection<String> permissionCodes)
            throws Exception {
        Map<String, UUID> byCode = permissionIdsByCode();
        List<String> permissionIds = new ArrayList<>(permissionCodes.size());
        for (String permCode : permissionCodes) {
            UUID permId = byCode.get(permCode);
            if (permId == null) {
                throw new IllegalArgumentException("Unknown permission code: " + permCode);
            }
            permissionIds.add(permId.toString());
        }
        performOkData(
                adminToken,
                put("/api/v1/admin/roles/{roleId}/permissions", roleId),
                Map.of("permissionIds", permissionIds));
    }

    public void replaceUserRoles(UUID userId, Collection<UUID> roleIds) throws Exception {
        String adminToken = loginAdmin();
        List<String> ids = roleIds.stream().map(UUID::toString).toList();
        performOkData(adminToken, put("/api/v1/admin/users/{userId}/roles", userId), Map.of("roleIds", ids));
    }

    public void assignRoleCodes(UUID userId, String... roleCodes) throws Exception {
        List<UUID> roleIds = new ArrayList<>(roleCodes.length);
        for (String code : roleCodes) {
            roleIds.add(roleIdByCode(code));
        }
        replaceUserRoles(userId, roleIds);
    }

    public void softDeleteUserAsAdmin(UUID userId) throws Exception {
        performOkData(loginAdmin(), delete("/api/v1/admin/users/{userId}", userId), null);
    }

    // ==================== 社交关注关系 ====================

    public void follow(String followerToken, UUID targetUserId) throws Exception {
        performOkData(followerToken, post("/api/v1/users/{userId}/follow", targetUserId), null);
    }

    public void follow(UUID followerId, UUID targetUserId) throws Exception {
        follow(loginUser(followerId), targetUserId);
    }

    public void unfollow(String followerToken, UUID targetUserId) throws Exception {
        performOkData(followerToken, delete("/api/v1/users/{userId}/follow", targetUserId), null);
    }

    public void mutualFollow(UUID userA, UUID userB) throws Exception {
        follow(userA, userB);
        follow(userB, userA);
    }

    // ==================== 两步预签名媒体直传与内部转码编排 ====================

    /** 申请预签名直传授权但不上传对象也不调 /complete，返回仅存在于 media_upload_sessions 的会话 ID。 */
    public UUID createIncompleteUploadSession(String uploaderToken, String mediaType) throws Exception {
        boolean isImage = "IMAGE".equalsIgnoreCase(mediaType);
        byte[] sample = isImage ? validPngBytes(100, 80) : validMp4Bytes(256);
        Map<String, Object> req = new LinkedHashMap<>();
        req.put("fileName", isImage ? "incomplete.png" : "incomplete.mp4");
        req.put("contentType", isImage ? "image/png" : "video/mp4");
        req.put("sizeBytes", sample.length);
        req.put("sha256", AbstractIntegrationTest.sha256Hex(sample));
        JsonNode data = performOkData(uploaderToken, post("/api/v1/media/uploads"), req);
        UUID sessionId = UUID.fromString(data.path("sessionId").asText());
        createdSessionIds.add(sessionId);
        return sessionId;
    }

    /** 兼容旧调用名：返回未 complete 的上传会话 ID（不是素材 ID）。 */
    public UUID createIncompleteUpload(String uploaderToken, String mediaType) throws Exception {
        return createIncompleteUploadSession(uploaderToken, mediaType);
    }

    public UploadedAsset uploadImage(UUID uploaderId) throws Exception {
        return uploadImage(loginUser(uploaderId));
    }

    public UploadedAsset uploadImage(String uploaderToken) throws Exception {
        byte[] png = validPngBytes(120, 90);
        Map<String, Object> createReq = new LinkedHashMap<>();
        createReq.put("fileName", "fixture.png");
        createReq.put("contentType", "image/png");
        createReq.put("sizeBytes", png.length);
        createReq.put("sha256", AbstractIntegrationTest.sha256Hex(png));
        JsonNode auth = performOkData(uploaderToken, post("/api/v1/media/uploads"), createReq);
        UUID sessionId = UUID.fromString(auth.path("sessionId").asText());
        createdSessionIds.add(sessionId);

        putPresigned(auth.path("originalUpload"), png);

        Map<String, Object> completeReq = new LinkedHashMap<>();
        completeReq.put("width", 120);
        completeReq.put("height", 90);
        completeReq.put("derivedUploaded", false);
        JsonNode completed = performOkData(
                uploaderToken, post("/api/v1/media/uploads/{sessionId}/complete", sessionId), completeReq);
        UUID assetId = UUID.fromString(completed.path("assetId").asText());
        createdAssetIds.add(assetId);
        return new UploadedAsset(assetId, "IMAGE", png);
    }

    public UploadedAsset uploadVideo(UUID uploaderId) throws Exception {
        return uploadVideo(loginUser(uploaderId), validMp4Bytes(2048));
    }

    public UploadedAsset uploadVideo(String uploaderToken) throws Exception {
        return uploadVideo(uploaderToken, validMp4Bytes(2048));
    }

    public UploadedAsset uploadVideo(String uploaderToken, byte[] mp4Bytes) throws Exception {
        Map<String, Object> createReq = new LinkedHashMap<>();
        createReq.put("fileName", "fixture.mp4");
        createReq.put("contentType", "video/mp4");
        createReq.put("sizeBytes", mp4Bytes.length);
        createReq.put("sha256", AbstractIntegrationTest.sha256Hex(mp4Bytes));
        JsonNode auth = performOkData(uploaderToken, post("/api/v1/media/uploads"), createReq);
        UUID sessionId = UUID.fromString(auth.path("sessionId").asText());
        createdSessionIds.add(sessionId);

        putPresigned(auth.path("originalUpload"), mp4Bytes);

        Map<String, Object> completeReq = new LinkedHashMap<>();
        completeReq.put("width", 1280);
        completeReq.put("height", 720);
        completeReq.put("durationSeconds", 6.0);
        completeReq.put("derivedUploaded", false);
        JsonNode completed = performOkData(
                uploaderToken, post("/api/v1/media/uploads/{sessionId}/complete", sessionId), completeReq);
        UUID assetId = UUID.fromString(completed.path("assetId").asText());
        createdAssetIds.add(assetId);
        return new UploadedAsset(assetId, "VIDEO", mp4Bytes);
    }

    public byte[] transcodeVideoToHls(UUID targetAssetId) throws Exception {
        byte[] streamBytes = new byte[4096];
        new Random(7L).nextBytes(streamBytes);
        transcodeVideoToHls(targetAssetId, streamBytes, DEFAULT_HLS_PLAYLIST);
        return streamBytes;
    }

    public void transcodeVideoToHls(UUID targetAssetId, byte[] streamBytes, String playlist) throws Exception {
        // 暂存其余待领视频行的原状态并在领单后立即还原，既保证本次 /claim 精确命中目标素材，又不污染同测试内其余未转码视频行
        Map<UUID, String> parkedStatuses = new LinkedHashMap<>();
        jdbcTemplate.query(
                """
                SELECT id, transcode_status
                  FROM media_assets
                 WHERE media_type = 'VIDEO'
                   AND id <> ?
                   AND transcode_status IN ('FALLBACK_READY', 'PROCESSING')
                """,
                rs -> {
                    parkedStatuses.put(rs.getObject("id", UUID.class), rs.getString("transcode_status"));
                },
                targetAssetId);
        if (!parkedStatuses.isEmpty()) {
            jdbcTemplate.update(
                    """
                    UPDATE media_assets
                       SET transcode_status = 'READY'
                     WHERE media_type = 'VIDEO'
                       AND id <> ?
                       AND transcode_status IN ('FALLBACK_READY', 'PROCESSING')
                    """,
                    targetAssetId);
        }
        JsonNode claimed;
        try {
            MvcResult claimResult = mockMvc.perform(
                            post(INTERNAL_JOBS_PATH + "/claim").header("X-Worker-Token", WORKER_TOKEN))
                    .andExpect(status().isOk())
                    .andReturn();
            claimed = objectMapper.readTree(claimResult.getResponse().getContentAsString(StandardCharsets.UTF_8));
        } finally {
            for (Map.Entry<UUID, String> entry : parkedStatuses.entrySet()) {
                jdbcTemplate.update(
                        "UPDATE media_assets SET transcode_status = ? WHERE id = ?", entry.getValue(), entry.getKey());
            }
        }
        assertEquals(targetAssetId.toString(), claimed.path("assetId").asText());
        int attempt = claimed.path("attempt").asInt();
        assertEquals(attempt, Math.max(1, attempt));

        String digest = AbstractIntegrationTest.sha256Hex(streamBytes);
        Map<String, Object> uploadTargetBody = new LinkedHashMap<>();
        uploadTargetBody.put("attempt", attempt);
        uploadTargetBody.put("sha256", digest);
        MvcResult targetResult = mockMvc.perform(post(INTERNAL_JOBS_PATH + "/{assetId}/upload-target", targetAssetId)
                        .header("X-Worker-Token", WORKER_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(uploadTargetBody)))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode uploadTarget =
                objectMapper.readTree(targetResult.getResponse().getContentAsString(StandardCharsets.UTF_8));
        putPresigned(uploadTarget, streamBytes);

        Map<String, Object> completeBody = new LinkedHashMap<>();
        completeBody.put("attempt", attempt);
        completeBody.put("playlist", playlist);
        completeBody.put("sizeBytes", streamBytes.length);
        completeBody.put("sha256", digest);
        completeBody.put("durationSeconds", 6.0);
        completeBody.put("width", 1280);
        completeBody.put("height", 720);
        mockMvc.perform(post(INTERNAL_JOBS_PATH + "/{assetId}/complete", targetAssetId)
                        .header("X-Worker-Token", WORKER_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(completeBody)))
                .andExpect(status().isNoContent());
    }

    /** 一步构造真实上传、按需转码完成并发布绑定的视频作品。 */
    public SeededVideoPost seedVideoPost(UUID authorId, String title, String visibility, boolean hlsReady)
            throws Exception {
        String authorToken = loginUser(authorId);
        UploadedAsset video = uploadVideo(authorToken);
        byte[] streamBytes = null;
        if (hlsReady) {
            streamBytes = transcodeVideoToHls(video.assetId());
        }
        UUID postId = createPost(authorToken, title, "视频正文", visibility, List.of(), List.of(video.assetId()));
        return new SeededVideoPost(postId, video.assetId(), authorId, video.bytes(), streamBytes);
    }

    // ==================== 作品发布、编辑、标签与后台治理 ====================

    public UUID createTextPost(UUID authorId, String title, String visibility) throws Exception {
        return createTextPost(loginUser(authorId), title, "正文：" + title, visibility, List.of());
    }

    public UUID createTextPost(
            String authorToken, String title, String content, String visibility, List<String> tagNames)
            throws Exception {
        return createPost(authorToken, title, content, visibility, tagNames, List.of());
    }

    public UUID createPost(
            String authorToken,
            String title,
            String content,
            String visibility,
            List<String> tagNames,
            List<UUID> assetIds)
            throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("title", title);
        body.put("content", content);
        body.put("visibility", visibility == null ? "PUBLIC" : visibility);
        if (tagNames != null && !tagNames.isEmpty()) {
            body.put("tagNames", tagNames);
        }
        if (assetIds != null && !assetIds.isEmpty()) {
            body.put("assetIds", assetIds.stream().map(UUID::toString).toList());
        }
        JsonNode data = performOkData(authorToken, post("/api/v1/posts"), body);
        UUID postId = UUID.fromString(data.path("postId").asText());
        createdPostIds.add(postId);
        if (tagNames != null) {
            for (String rawName : tagNames) {
                findTagIdByName(rawName).ifPresent(createdTagIds::add);
            }
        }
        return postId;
    }

    /**
     * 通过真实业务接口将作品推进至任意 {@code (visibility, targetStatus)} 组合：
     * {@code PRIVATE + TAKEDOWN} 按「先公开建帖 -> 后台下架 -> 作者改私密」真实路径达成，不直写状态列。
     */
    public UUID createPostWithState(
            UUID authorId,
            String title,
            String content,
            String visibility,
            String targetStatus,
            List<String> tagNames,
            List<UUID> assetIds)
            throws Exception {
        String authorToken = loginUser(authorId);
        String resolvedVisibility = visibility == null ? "PUBLIC" : visibility;
        String resolvedStatus = targetStatus == null ? "PUBLISHED" : targetStatus;
        if ("TAKEDOWN".equals(resolvedStatus) && "PRIVATE".equals(resolvedVisibility)) {
            UUID postId = createPost(authorToken, title, content, "PUBLIC", tagNames, assetIds);
            takedownPostAsAdmin(postId);
            updatePost(authorToken, postId, title, content, "PRIVATE", tagNames, assetIds);
            return postId;
        }
        UUID postId = createPost(authorToken, title, content, resolvedVisibility, tagNames, assetIds);
        if ("TAKEDOWN".equals(resolvedStatus)) {
            takedownPostAsAdmin(postId);
        } else if ("DELETED".equals(resolvedStatus)) {
            deletePost(authorToken, postId);
        } else if (!"PUBLISHED".equals(resolvedStatus)) {
            throw new IllegalArgumentException("Unsupported post status: " + resolvedStatus);
        }
        return postId;
    }

    public void updatePost(
            String authorToken,
            UUID postId,
            String title,
            String content,
            String visibility,
            List<String> tagNames,
            List<UUID> assetIds)
            throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("title", title);
        body.put("content", content);
        body.put("visibility", visibility == null ? "PUBLIC" : visibility);
        body.put("tagNames", tagNames == null ? List.of() : tagNames);
        body.put(
                "assetIds",
                assetIds == null
                        ? List.of()
                        : assetIds.stream().map(UUID::toString).toList());
        performOkData(authorToken, put("/api/v1/posts/{postId}", postId), body);
        if (tagNames != null) {
            for (String rawName : tagNames) {
                findTagIdByName(rawName).ifPresent(createdTagIds::add);
            }
        }
    }

    public void deletePost(String authorToken, UUID postId) throws Exception {
        performOkData(authorToken, delete("/api/v1/posts/{postId}", postId), null);
    }

    public void takedownPostAsAdmin(UUID postId) throws Exception {
        performOkData(loginAdmin(), post("/api/v1/admin/posts/{postId}/takedown", postId), null);
    }

    public void restorePostAsAdmin(UUID postId) throws Exception {
        performOkData(loginAdmin(), post("/api/v1/admin/posts/{postId}/restore", postId), null);
    }

    public void deletePostAsAdmin(UUID postId) throws Exception {
        performOkData(loginAdmin(), delete("/api/v1/admin/posts/{postId}", postId), null);
    }

    public UUID tagIdByName(String normalizedName) {
        UUID tagId = jdbcTemplate.queryForObject(
                "SELECT id FROM tags WHERE name = ?", UUID.class, normalizeTagLookup(normalizedName));
        if (tagId != null) {
            createdTagIds.add(tagId);
        }
        return tagId;
    }

    private java.util.Optional<UUID> findTagIdByName(String rawName) {
        List<UUID> ids = jdbcTemplate.queryForList(
                "SELECT id FROM tags WHERE name = ?", UUID.class, normalizeTagLookup(rawName));
        return ids.isEmpty() ? java.util.Optional.empty() : java.util.Optional.of(ids.getFirst());
    }

    private static String normalizeTagLookup(String rawName) {
        String stripped = rawName.strip();
        while (stripped.startsWith("#")) {
            stripped = stripped.substring(1).strip();
        }
        return stripped.toLowerCase(java.util.Locale.ROOT);
    }

    // ==================== 作品互动、评论与举报 ====================

    public void likePost(String token, UUID postId) throws Exception {
        performOkData(token, post("/api/v1/posts/{postId}/likes", postId), null);
    }

    public void unlikePost(String token, UUID postId) throws Exception {
        performOkData(token, delete("/api/v1/posts/{postId}/likes", postId), null);
    }

    public void collectPost(String token, UUID postId) throws Exception {
        performOkData(token, post("/api/v1/posts/{postId}/collects", postId), null);
    }

    public void uncollectPost(String token, UUID postId) throws Exception {
        performOkData(token, delete("/api/v1/posts/{postId}/collects", postId), null);
    }

    public void ratePost(String token, UUID postId, int score) throws Exception {
        performOkData(token, put("/api/v1/posts/{postId}/rating", postId), Map.of("score", score));
    }

    public UUID createComment(String token, UUID postId, UUID parentId, String content) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("content", content);
        if (parentId != null) {
            body.put("parentId", parentId.toString());
        }
        JsonNode data = performOkData(token, post("/api/v1/posts/{postId}/comments", postId), body);
        return UUID.fromString(data.path("commentId").asText());
    }

    public void likeComment(String token, UUID commentId) throws Exception {
        performOkData(token, post("/api/v1/comments/{commentId}/likes", commentId), null);
    }

    public void reportComment(String token, UUID commentId, String reason) throws Exception {
        performOkData(token, post("/api/v1/comments/{commentId}/reports", commentId), Map.of("reason", reason));
    }

    // ==================== 活跃流水写入与 created_at 时间回拨（仅 UPDATE，零裸 INSERT） ====================

    public UUID recordActivityAt(UUID userId, ActivityAction action, UUID targetId, Instant createdAt) {
        if (activityLogRecorder == null) {
            throw new IllegalStateException("ActivityLogRecorder was not provided to BusinessApiFixture");
        }
        UUID logId = activityLogRecorder.record(userId, action, targetId);
        if (createdAt != null) {
            backdateActivityLogCreatedAt(logId, createdAt);
        }
        return logId;
    }

    public void backdateUserCreatedAt(UUID userId, Instant createdAt) {
        jdbcTemplate.update(
                "UPDATE sys_user SET created_at = ? WHERE id = ?", createdAt.atOffset(ZoneOffset.UTC), userId);
    }

    public void backdatePostCreatedAt(UUID postId, Instant createdAt) {
        var offset = createdAt.atOffset(ZoneOffset.UTC);
        jdbcTemplate.update("UPDATE posts SET created_at = ?, updated_at = ? WHERE id = ?", offset, offset, postId);
    }

    public void backdateActivityLogCreatedAt(UUID logId, Instant createdAt) {
        jdbcTemplate.update(
                "UPDATE user_activity_logs SET created_at = ? WHERE id = ?", createdAt.atOffset(ZoneOffset.UTC), logId);
    }

    public void backdateCommentReportCreatedAt(UUID commentId, UUID reporterId, Instant createdAt) {
        jdbcTemplate.update(
                "UPDATE comment_reports SET created_at = ? WHERE comment_id = ? AND reporter_id = ?",
                createdAt.atOffset(ZoneOffset.UTC),
                commentId,
                reporterId);
    }

    // ==================== 最小合法媒体魔数字节构造 ====================

    public static byte[] validPngBytes(int width, int height) {
        byte[] content = new byte[48];
        new Random(7L).nextBytes(content);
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

    public static byte[] validJpegBytes(int length) {
        byte[] content = new byte[Math.max(32, length)];
        new Random(length).nextBytes(content);
        content[0] = (byte) 0xFF;
        content[1] = (byte) 0xD8;
        content[2] = (byte) 0xFF;
        return content;
    }

    public static byte[] validMp4Bytes(int length) {
        byte[] content = new byte[Math.max(32, length)];
        new Random(42L + content.length).nextBytes(content);
        content[0] = 0;
        content[1] = 0;
        content[2] = 0;
        content[3] = 24;
        content[4] = 'f';
        content[5] = 't';
        content[6] = 'y';
        content[7] = 'p';
        content[8] = 'i';
        content[9] = 's';
        content[10] = 'o';
        content[11] = 'm';
        return content;
    }

    // ==================== 内部 HTTP 执行辅助 ====================

    private JsonNode performOkData(String token, MockHttpServletRequestBuilder builder, Object body) throws Exception {
        if (token != null) {
            builder.header(HttpHeaders.AUTHORIZATION, bearer(token));
        }
        if (body != null) {
            builder.contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body));
        }
        MvcResult result = mockMvc.perform(builder)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andReturn();
        return objectMapper
                .readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .path("data");
    }

    private void putPresigned(JsonNode target, byte[] bytes) {
        String url = target.path("url").asText();
        HttpRequest.Builder builder =
                HttpRequest.newBuilder(URI.create(url)).PUT(HttpRequest.BodyPublishers.ofByteArray(bytes));
        target.path("headers")
                .fields()
                .forEachRemaining(
                        entry -> builder.header(entry.getKey(), entry.getValue().asText()));
        try {
            HttpResponse<byte[]> response = httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, response.statusCode(), "Presigned PUT failed for " + url);
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to PUT presigned object " + url, ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while uploading presigned object " + url, ex);
        }
    }

    private static void collectPermissionNodes(JsonNode nodes, Map<String, UUID> out) {
        if (nodes == null || !nodes.isArray()) {
            return;
        }
        for (JsonNode node : nodes) {
            String code = node.path("code").asText("");
            String id = node.path("permissionId").asText("");
            if (!code.isEmpty() && !id.isEmpty()) {
                out.put(code, UUID.fromString(id));
            }
            collectPermissionNodes(node.path("children"), out);
        }
    }

    public record TestAccount(UUID userId, String username, String email, String token) {}

    public record UploadedAsset(UUID assetId, String mediaType, byte[] bytes) {}

    public record SeededVideoPost(UUID postId, UUID assetId, UUID authorId, byte[] sourceBytes, byte[] streamBytes) {}
}
