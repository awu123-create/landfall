package com.landfall.module.post.internal;

import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.landfall.common.id.UuidV7Generator;
import com.landfall.support.AbstractIntegrationTest;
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

@AutoConfigureMockMvc
class PostEditDeleteIT extends AbstractIntegrationTest {

    private static final String EDIT_PATH = "/api/v1/posts/{postId}/edit";
    private static final String POST_PATH = "/api/v1/posts/{postId}";

    private final MockMvc mockMvc;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbcTemplate;
    private final List<UUID> createdUserIds = new ArrayList<>();

    @Autowired
    PostEditDeleteIT(MockMvc mockMvc, ObjectMapper objectMapper, JdbcTemplate jdbcTemplate) {
        this.mockMvc = mockMvc;
        this.objectMapper = objectMapper;
        this.jdbcTemplate = jdbcTemplate;
    }

    @AfterEach
    void cleanupCreatedUsers() {
        for (UUID userId : createdUserIds) {
            // posts 删除会级联 post_tags，并把已绑素材的 post_id 置空
            jdbcTemplate.update("DELETE FROM posts WHERE author_id = ?", userId);
            jdbcTemplate.update("DELETE FROM media_assets WHERE uploader_id = ?", userId);
            jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", userId);
        }
        createdUserIds.clear();
    }

    @Test
    void editDraft_returnsContentTagsAndAssetsInDisplayOrder() throws Exception {
        UUID author = registerUser("edit_draft_");
        String token = login(accountOf(author));
        UUID first = createImageAsset(author);
        UUID second = createImageAsset(author);
        UUID postId = createPost(token, "原始标题", "原始正文", List.of("Java", "#Backend"), List.of(second, first));

        mockMvc.perform(get(EDIT_PATH, postId).header(HttpHeaders.AUTHORIZATION, bearer(token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.postId").value(postId.toString()))
                .andExpect(jsonPath("$.data.title").value("原始标题"))
                .andExpect(jsonPath("$.data.content").value("原始正文"))
                .andExpect(jsonPath("$.data.visibility").value("PUBLIC"))
                .andExpect(jsonPath("$.data.tagNames", containsInAnyOrder("java", "backend")))
                .andExpect(jsonPath("$.data.assetIds[0]").value(second.toString()))
                .andExpect(jsonPath("$.data.assetIds[1]").value(first.toString()))
                .andExpect(jsonPath("$.data.media[0].assetId").value(second.toString()))
                .andExpect(jsonPath("$.data.media[0].mediaType").value("IMAGE"))
                .andExpect(jsonPath("$.data.media[0].rawUrl").isNotEmpty())
                .andExpect(jsonPath("$.data.media[1].assetId").value(first.toString()));
    }

    @Test
    void updatePost_replacesTagsAndRebindsAssetsInNewOrder() throws Exception {
        UUID author = registerUser("edit_update_");
        String token = login(accountOf(author));
        UUID kept = createImageAsset(author);
        UUID added = createImageAsset(author);
        UUID postId = createPost(token, "旧标题", "旧正文", List.of("old"), List.of(kept));

        updatePost(token, postId, "新标题", "新正文", List.of("new"), List.of(added, kept))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));

        mockMvc.perform(get(EDIT_PATH, postId).header(HttpHeaders.AUTHORIZATION, bearer(token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.title").value("新标题"))
                .andExpect(jsonPath("$.data.content").value("新正文"))
                .andExpect(jsonPath("$.data.tagNames").value(containsInAnyOrder("new")))
                .andExpect(jsonPath("$.data.assetIds[0]").value(added.toString()))
                .andExpect(jsonPath("$.data.assetIds[1]").value(kept.toString()));

        assertEquals(0, sortOrderOf(added));
        assertEquals(1, sortOrderOf(kept));
        assertEquals("IMAGE", postTypeOf(postId));
    }

    @Test
    void updatePost_rejectsNonAuthorWithoutTouchingContent() throws Exception {
        UUID author = registerUser("edit_owner_");
        UUID other = registerUser("edit_other_");
        String authorToken = login(accountOf(author));
        String otherToken = login(accountOf(other));
        UUID asset = createImageAsset(author);
        UUID postId = createPost(authorToken, "作者标题", "作者正文", List.of("owner"), List.of(asset));

        updatePost(otherToken, postId, "篡改标题", "篡改正文", List.of(), List.of())
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30001));

        assertEquals("作者标题", titleOf(postId));
    }

    @Test
    void updatePost_rollsBackWhenAssetBelongsToAnotherUser() throws Exception {
        UUID author = registerUser("edit_rb_a_");
        UUID other = registerUser("edit_rb_b_");
        String authorToken = login(accountOf(author));
        UUID ownAsset = createImageAsset(author);
        UUID foreignAsset = createImageAsset(other);
        UUID postId = createPost(authorToken, "回滚标题", "回滚正文", List.of("rollback"), List.of(ownAsset));

        updatePost(authorToken, postId, "改动后标题", "改动后正文", List.of("changed"), List.of(foreignAsset))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(30106));

        // 解绑发生在校验之前，失败必须整体回滚：标题未改、旧素材仍绑定原作品
        assertEquals("回滚标题", titleOf(postId));
        assertEquals(postId.toString(), boundPostIdOf(ownAsset));
        assertNull(boundPostIdOf(foreignAsset));
    }

    @Test
    void deletePost_isIdempotentAndHidesEditDraft() throws Exception {
        UUID author = registerUser("edit_delete_");
        String token = login(accountOf(author));
        UUID asset = createImageAsset(author);
        UUID postId = createPost(token, "待删标题", "待删正文", List.of("delete"), List.of(asset));

        mockMvc.perform(delete(POST_PATH, postId).header(HttpHeaders.AUTHORIZATION, bearer(token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));
        mockMvc.perform(delete(POST_PATH, postId).header(HttpHeaders.AUTHORIZATION, bearer(token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));

        mockMvc.perform(get(EDIT_PATH, postId).header(HttpHeaders.AUTHORIZATION, bearer(token)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30001));

        assertEquals("DELETED", statusOf(postId));
        // 逻辑删除只改 status，可见性保持原值
        assertEquals("PUBLIC", visibilityOf(postId));
        // 媒体绑定不被删除动作破坏
        assertEquals(postId.toString(), boundPostIdOf(asset));
    }

    @Test
    void updateDeletedPost_returnsNotFound() throws Exception {
        UUID author = registerUser("edit_deleted_");
        String token = login(accountOf(author));
        UUID postId = createPost(token, "已删标题", "已删正文", List.of(), List.of());
        mockMvc.perform(delete(POST_PATH, postId).header(HttpHeaders.AUTHORIZATION, bearer(token)))
                .andExpect(status().isOk());

        updatePost(token, postId, "复活标题", "复活正文", List.of(), List.of())
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30001));
    }

    private org.springframework.test.web.servlet.ResultActions updatePost(
            String token, UUID postId, String title, String content, List<String> tags, List<UUID> assetIds)
            throws Exception {
        return mockMvc.perform(put(POST_PATH, postId)
                .header(HttpHeaders.AUTHORIZATION, bearer(token))
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                        "title", title,
                        "content", content,
                        "visibility", "PUBLIC",
                        "tagNames", tags,
                        "assetIds", assetIds.stream().map(UUID::toString).toList()))));
    }

    private UUID createPost(String token, String title, String content, List<String> tags, List<UUID> assetIds)
            throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/posts")
                        .header(HttpHeaders.AUTHORIZATION, bearer(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "title", title,
                                "content", content,
                                "visibility", "PUBLIC",
                                "tagNames", tags,
                                "assetIds",
                                        assetIds.stream().map(UUID::toString).toList()))))
                .andExpect(status().isOk())
                .andReturn();
        return UUID.fromString(objectMapper
                .readTree(result.getResponse().getContentAsString())
                .at("/data/postId")
                .asText());
    }

    private UUID createImageAsset(UUID uploaderId) {
        UUID assetId = UuidV7Generator.generate();
        jdbcTemplate.update(
                """
                INSERT INTO media_assets
                    (id, uploader_id, media_type, object_key, play_mode, transcode_status, uploaded_at, metadata)
                VALUES (?::uuid, ?::uuid, 'IMAGE', ?, 'IMAGE', 'READY', now(), '{}'::jsonb)
                """,
                assetId.toString(),
                uploaderId.toString(),
                "media/" + assetId + "/original.jpg");
        return assetId;
    }

    private int sortOrderOf(UUID assetId) {
        Integer sortOrder = jdbcTemplate.queryForObject(
                "SELECT sort_order FROM media_assets WHERE id = ?::uuid", Integer.class, assetId.toString());
        return sortOrder == null ? -1 : sortOrder;
    }

    private String boundPostIdOf(UUID assetId) {
        return jdbcTemplate.queryForObject(
                "SELECT post_id::text FROM media_assets WHERE id = ?::uuid", String.class, assetId.toString());
    }

    private String titleOf(UUID postId) {
        return jdbcTemplate.queryForObject(
                "SELECT title FROM posts WHERE id = ?::uuid", String.class, postId.toString());
    }

    private String postTypeOf(UUID postId) {
        return jdbcTemplate.queryForObject(
                "SELECT post_type FROM posts WHERE id = ?::uuid", String.class, postId.toString());
    }

    private String statusOf(UUID postId) {
        return jdbcTemplate.queryForObject(
                "SELECT status FROM posts WHERE id = ?::uuid", String.class, postId.toString());
    }

    private String visibilityOf(UUID postId) {
        return jdbcTemplate.queryForObject(
                "SELECT visibility FROM posts WHERE id = ?::uuid", String.class, postId.toString());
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
