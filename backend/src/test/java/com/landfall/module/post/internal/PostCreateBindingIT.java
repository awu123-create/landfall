package com.landfall.module.post.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.landfall.common.id.UuidV7Generator;
import com.landfall.support.AbstractIntegrationTest;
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/** 发帖绑定链路：素材形态推导、按请求顺序写 sort_order、以及不可绑定素材时整体回滚。 */
@AutoConfigureMockMvc
class PostCreateBindingIT extends AbstractIntegrationTest {

    private static final String POSTS_PATH = "/api/v1/posts";

    private final MockMvc mockMvc;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbcTemplate;
    private final List<UUID> createdUserIds = new ArrayList<>();
    private final List<UUID> createdPostIds = new ArrayList<>();
    private final List<UUID> createdAssetIds = new ArrayList<>();

    @Autowired
    PostCreateBindingIT(MockMvc mockMvc, ObjectMapper objectMapper, JdbcTemplate jdbcTemplate) {
        this.mockMvc = mockMvc;
        this.objectMapper = objectMapper;
        this.jdbcTemplate = jdbcTemplate;
    }

    @AfterEach
    void cleanup() {
        for (UUID postId : createdPostIds) {
            // post_tags 级联删除，media_assets.post_id 由外键置空
            jdbcTemplate.update("DELETE FROM posts WHERE id = ?", postId);
        }
        for (UUID assetId : createdAssetIds) {
            jdbcTemplate.update("DELETE FROM media_assets WHERE id = ?", assetId);
        }
        for (UUID userId : createdUserIds) {
            jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", userId);
        }
        createdPostIds.clear();
        createdAssetIds.clear();
        createdUserIds.clear();
    }

    @Test
    void createImagePost_bindsAssetsInRequestOrder() throws Exception {
        UUID author = registerUser("bind_img_");
        String token = login(accountOf(author));
        UUID first = insertAsset(author, "IMAGE");
        UUID second = insertAsset(author, "IMAGE");
        UUID third = insertAsset(author, "IMAGE");

        // 故意用 3、1、2 的顺序提交，验证 sort_order 完全跟随请求顺序
        UUID postId = createPost(
                token, postBody("三图作品", "图文正文", List.of(third.toString(), first.toString(), second.toString())));

        assertEquals("IMAGE", postTypeOf(postId));
        assertEquals(List.of(third, first, second), boundAssetIdsOf(postId));
        assertEquals(0, sortOrderOf(postId, third));
        assertEquals(1, sortOrderOf(postId, first));
        assertEquals(2, sortOrderOf(postId, second));
    }

    @Test
    void createVideoPost_derivesVideoType() throws Exception {
        UUID author = registerUser("bind_vid_");
        String token = login(accountOf(author));
        UUID video = insertAsset(author, "VIDEO");

        UUID postId = createPost(token, postBody("短视频", "视频正文", List.of(video.toString())));

        assertEquals("VIDEO", postTypeOf(postId));
        assertEquals(List.of(video), boundAssetIdsOf(postId));
    }

    @Test
    void createPostWithoutAssets_staysText() throws Exception {
        UUID author = registerUser("bind_txt_");
        String token = login(accountOf(author));

        UUID postId = createPost(token, postBody("纯文本", "只有正文", List.of()));

        assertEquals("TEXT", postTypeOf(postId));
        assertEquals(List.of(), boundAssetIdsOf(postId));
    }

    @Test
    void createPost_rejectsMixedImageAndVideo() throws Exception {
        UUID author = registerUser("bind_mix_");
        String token = login(accountOf(author));
        UUID image = insertAsset(author, "IMAGE");
        UUID video = insertAsset(author, "VIDEO");

        createPostExpectingFailure(
                token, postBody("混排", "混排正文", List.of(image.toString(), video.toString())), 30109, 400);
        assertEquals(0, countPostsOf(author));
        assertUnbound(image);
        assertUnbound(video);
    }

    @Test
    void createPost_rejectsMoreThanNineImages() throws Exception {
        UUID author = registerUser("bind_ten_");
        String token = login(accountOf(author));
        List<String> assetIds = new ArrayList<>();
        for (int index = 0; index < 10; index++) {
            assetIds.add(insertAsset(author, "IMAGE").toString());
        }

        createPostExpectingFailure(token, postBody("十图", "十图正文", assetIds), 30108, 400);
        assertEquals(0, countPostsOf(author));
    }

    @Test
    void createPost_withForeignAsset_isRejectedAndNothingPersisted() throws Exception {
        UUID author = registerUser("bind_own_");
        UUID stranger = registerUser("bind_other_");
        String token = login(accountOf(author));
        UUID ownFirst = insertAsset(author, "IMAGE");
        UUID ownSecond = insertAsset(author, "IMAGE");
        UUID foreign = insertAsset(stranger, "IMAGE");

        createPostExpectingFailure(
                token, postBody("越权", "越权正文", List.of(ownFirst.toString(), foreign.toString())), 30106, 403);

        assertEquals(0, countPostsOf(author));
        assertUnbound(ownFirst);
        assertUnbound(ownSecond);
    }

    @Test
    void createPost_rejectsAssetAlreadyBoundToAnotherPost() throws Exception {
        UUID author = registerUser("bind_dup_");
        String token = login(accountOf(author));
        UUID asset = insertAsset(author, "IMAGE");

        createPost(token, postBody("第一篇", "第一篇正文", List.of(asset.toString())));

        createPostExpectingFailure(token, postBody("第二篇", "第二篇正文", List.of(asset.toString())), 30107, 400);
        assertEquals(1, countPostsOf(author));
    }

    @Test
    void createPost_rejectsIncompleteUploadAssetAndRollsBack() throws Exception {
        UUID author = registerUser("bind_incomplete_");
        String token = login(accountOf(author));
        UUID incomplete = insertIncompleteAsset(author, "IMAGE");
        UUID complete = insertAsset(author, "IMAGE");

        // 未完成直传确认（uploaded_at IS NULL）的素材必须被 30112 拒绝，且整体回滚不落任何作品
        createPostExpectingFailure(
                token, postBody("未传完", "未传完正文", List.of(incomplete.toString(), complete.toString())), 30112, 400);

        assertEquals(0, countPostsOf(author));
        assertUnbound(incomplete);
        assertUnbound(complete);
        // 素材行本身保留，等待客户端重传或孤儿清理
        assertEquals(1, countAssets(incomplete));
    }

    @Test
    void createPost_rejectsTooManyTags() throws Exception {
        UUID author = registerUser("bind_tag_");
        String token = login(accountOf(author));
        List<String> tags = new ArrayList<>();
        for (int index = 0; index < 11; index++) {
            tags.add("tag" + index);
        }
        Map<String, Object> body = postBody("标签过多", "标签过多正文", List.of());
        body.put("tagNames", tags);

        createPostExpectingFailure(token, body, 30201, 400);
        assertEquals(0, countPostsOf(author));
    }

    @Test
    void createPost_rejectsOverlongTag() throws Exception {
        UUID author = registerUser("bind_long_");
        String token = login(accountOf(author));
        Map<String, Object> body = postBody("超长标签", "超长标签正文", List.of());
        body.put("tagNames", List.of("标".repeat(51)));

        createPostExpectingFailure(token, body, 30202, 400);
        assertEquals(0, countPostsOf(author));
    }

    private UUID createPost(String token, Map<String, Object> body) throws Exception {
        MvcResult result = mockMvc.perform(post(POSTS_PATH)
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(HttpHeaders.AUTHORIZATION, bearer(token))
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andReturn();
        UUID postId = UUID.fromString(objectMapper
                .readTree(result.getResponse().getContentAsString())
                .at("/data/postId")
                .asText());
        createdPostIds.add(postId);
        return postId;
    }

    private void createPostExpectingFailure(String token, Map<String, Object> body, int expectedCode, int httpStatus)
            throws Exception {
        mockMvc.perform(post(POSTS_PATH)
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(HttpHeaders.AUTHORIZATION, bearer(token))
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().is(httpStatus))
                .andExpect(jsonPath("$.code").value(expectedCode));
    }

    private Map<String, Object> postBody(String title, String content, List<String> assetIds) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("title", title);
        body.put("content", content);
        body.put("visibility", "PUBLIC");
        body.put("assetIds", assetIds);
        return body;
    }

    private UUID insertAsset(UUID uploaderId, String mediaType) {
        UUID assetId = UuidV7Generator.generate();
        boolean isImage = "IMAGE".equals(mediaType);
        jdbcTemplate.update(
                """
                INSERT INTO media_assets (id, uploader_id, media_type, object_key, play_mode,
                                           transcode_status, uploaded_at, metadata)
                VALUES (?, ?, ?, ?, ?, ?, now(), '{}'::jsonb)
                """,
                assetId,
                uploaderId,
                mediaType,
                "media/" + assetId + (isImage ? "/original.jpg" : "/original.mp4"),
                isImage ? "IMAGE" : "RANGE",
                isImage ? "READY" : "FALLBACK_READY");
        createdAssetIds.add(assetId);
        return assetId;
    }

    /** 直传未完成确认（uploaded_at IS NULL）的意向行：发帖必须拒绝且事务回滚。 */
    private UUID insertIncompleteAsset(UUID uploaderId, String mediaType) {
        UUID assetId = UuidV7Generator.generate();
        boolean isImage = "IMAGE".equals(mediaType);
        jdbcTemplate.update(
                """
                INSERT INTO media_assets (id, uploader_id, media_type, object_key, play_mode,
                                           transcode_status, metadata)
                VALUES (?, ?, ?, ?, ?, ?, '{}'::jsonb)
                """,
                assetId,
                uploaderId,
                mediaType,
                "media/" + assetId + (isImage ? "/original.jpg" : "/original.mp4"),
                isImage ? "IMAGE" : "RANGE",
                isImage ? "READY" : "FALLBACK_READY");
        createdAssetIds.add(assetId);
        return assetId;
    }

    private String postTypeOf(UUID postId) {
        return jdbcTemplate.queryForObject("SELECT post_type FROM posts WHERE id = ?", String.class, postId);
    }

    private List<UUID> boundAssetIdsOf(UUID postId) {
        return jdbcTemplate.queryForList(
                "SELECT id FROM media_assets WHERE post_id = ? ORDER BY sort_order", UUID.class, postId);
    }

    private int sortOrderOf(UUID postId, UUID assetId) {
        Integer sortOrder = jdbcTemplate.queryForObject(
                "SELECT sort_order FROM media_assets WHERE post_id = ? AND id = ?", Integer.class, postId, assetId);
        return sortOrder == null ? -1 : sortOrder;
    }

    private int countPostsOf(UUID authorId) {
        Integer rows =
                jdbcTemplate.queryForObject("SELECT COUNT(*) FROM posts WHERE author_id = ?", Integer.class, authorId);
        return rows == null ? 0 : rows;
    }

    private int countAssets(UUID assetId) {
        Integer rows =
                jdbcTemplate.queryForObject("SELECT COUNT(*) FROM media_assets WHERE id = ?", Integer.class, assetId);
        return rows == null ? 0 : rows;
    }

    private void assertUnbound(UUID assetId) {
        assertNull(jdbcTemplate.queryForObject("SELECT post_id FROM media_assets WHERE id = ?", UUID.class, assetId));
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
}
