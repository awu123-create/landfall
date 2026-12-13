package com.landfall.module.post;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.common.api.PageResult;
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
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@AutoConfigureMockMvc
class PostModerationIT extends AbstractIntegrationTest {

    private final MockMvc mockMvc;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbcTemplate;
    private final PostModerationService postModerationService;
    private final TagModerationService tagModerationService;
    private final PostAccessPolicy postAccessPolicy;

    private final List<UUID> createdUserIds = new ArrayList<>();
    private final List<UUID> createdPostIds = new ArrayList<>();
    private final List<UUID> createdTagIds = new ArrayList<>();
    private final List<UUID> createdAssetIds = new ArrayList<>();

    @Autowired
    PostModerationIT(
            MockMvc mockMvc,
            ObjectMapper objectMapper,
            JdbcTemplate jdbcTemplate,
            PostModerationService postModerationService,
            TagModerationService tagModerationService,
            PostAccessPolicy postAccessPolicy) {
        this.mockMvc = mockMvc;
        this.objectMapper = objectMapper;
        this.jdbcTemplate = jdbcTemplate;
        this.postModerationService = postModerationService;
        this.tagModerationService = tagModerationService;
        this.postAccessPolicy = postAccessPolicy;
    }

    @AfterEach
    void cleanup() {
        for (UUID assetId : createdAssetIds) {
            jdbcTemplate.update("DELETE FROM media_assets WHERE id = ?", assetId);
        }
        for (UUID postId : createdPostIds) {
            jdbcTemplate.update("DELETE FROM post_tags WHERE post_id = ?", postId);
            jdbcTemplate.update("DELETE FROM posts WHERE id = ?", postId);
        }
        for (UUID tagId : createdTagIds) {
            jdbcTemplate.update("DELETE FROM post_tags WHERE tag_id = ?", tagId);
            jdbcTemplate.update("DELETE FROM tags WHERE id = ?", tagId);
        }
        for (UUID userId : createdUserIds) {
            jdbcTemplate.update("DELETE FROM media_assets WHERE uploader_id = ?", userId);
            jdbcTemplate.update("DELETE FROM posts WHERE author_id = ?", userId);
            jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", userId);
        }
        createdPostIds.clear();
        createdTagIds.clear();
        createdUserIds.clear();
    }

    @Test
    void search_filtersByStatusAuthorKeywordAndPaginates() throws Exception {
        String token = "seamark" + suffix();
        UUID alice = registerUser("mod_a_");
        UUID bob = registerUser("mod_b_");
        UUID alicePublished = createPost(alice, "trip " + token, "PUBLISHED");
        UUID aliceDeleted = createPost(alice, "draft " + token, "DELETED");
        UUID bobPublished = createPost(bob, "story " + token, "PUBLISHED");

        PageResult<PostAdminSummary> byAuthor =
                postModerationService.search(new PostAdminQuery(null, null, null, alice, 1, 10));
        assertEquals(2, byAuthor.total());
        assertTrue(byAuthor.items().stream().anyMatch(item -> item.postId().equals(alicePublished)));
        assertTrue(byAuthor.items().stream().anyMatch(item -> item.postId().equals(aliceDeleted)));
        assertTrue(byAuthor.items().stream().allMatch(item -> item.authorNickname() != null));

        PageResult<PostAdminSummary> deletedByAuthor =
                postModerationService.search(new PostAdminQuery("DELETED", null, null, alice, 1, 10));
        assertEquals(1, deletedByAuthor.total());
        assertEquals(aliceDeleted, deletedByAuthor.items().get(0).postId());
        assertEquals("DELETED", deletedByAuthor.items().get(0).status());
        assertEquals("PUBLIC", deletedByAuthor.items().get(0).visibility());

        PageResult<PostAdminSummary> byKeyword =
                postModerationService.search(new PostAdminQuery(null, token, null, null, 1, 10));
        assertEquals(3, byKeyword.total());
        assertTrue(byKeyword.items().stream().anyMatch(item -> item.postId().equals(bobPublished)));

        PageResult<PostAdminSummary> firstPage =
                postModerationService.search(new PostAdminQuery(null, token, null, null, 1, 2));
        assertEquals(2, firstPage.items().size());
        assertEquals(3, firstPage.total());
        assertTrue(firstPage.hasMore());

        PageResult<PostAdminSummary> secondPage =
                postModerationService.search(new PostAdminQuery(null, token, null, null, 2, 2));
        assertEquals(1, secondPage.items().size());
        assertFalse(secondPage.hasMore());

        BusinessException invalidStatus = assertThrows(
                BusinessException.class,
                () -> postModerationService.search(new PostAdminQuery("ARCHIVED", null, null, null, 1, 10)));
        assertEquals(ErrorCode.BAD_REQUEST, invalidStatus.getErrorCode());
    }

    @Test
    void takedown_keepsVisibilityAndHidesFromPublicView() throws Exception {
        UUID alice = registerUser("mod_t_");
        UUID postId = createPost(alice, "violating content " + suffix(), "PUBLISHED");

        postModerationService.takedown(postId);

        Map<String, Object> row = queryPost(postId);
        assertEquals("TAKEDOWN", row.get("status"));
        assertEquals("PUBLIC", row.get("visibility"));
        assertFalse(postAccessPolicy.canView(null, alice.toString(), "TAKEDOWN", "PUBLIC", false));
        assertTrue(postAccessPolicy.canView(alice.toString(), alice.toString(), "TAKEDOWN", "PUBLIC", false));

        BusinessException again = assertThrows(BusinessException.class, () -> postModerationService.takedown(postId));
        assertEquals(ErrorCode.POST_NOT_FOUND, again.getErrorCode());
    }

    @Test
    void restore_onlyAppliesToTakedownPosts() throws Exception {
        UUID alice = registerUser("mod_r_");
        UUID postId = createPost(alice, "restorable content " + suffix(), "PUBLISHED");

        BusinessException notTakedown =
                assertThrows(BusinessException.class, () -> postModerationService.restore(postId));
        assertEquals(ErrorCode.POST_NOT_FOUND, notTakedown.getErrorCode());

        postModerationService.takedown(postId);
        postModerationService.restore(postId);

        Map<String, Object> row = queryPost(postId);
        assertEquals("PUBLISHED", row.get("status"));
        assertEquals("PUBLIC", row.get("visibility"));
    }

    @Test
    void softDelete_isNotRepeatableAndBlocksFurtherTakedown() throws Exception {
        UUID alice = registerUser("mod_d_");
        UUID postId = createPost(alice, "content to delete " + suffix(), "PUBLISHED");

        postModerationService.softDelete(postId);
        assertEquals("DELETED", queryPost(postId).get("status"));
        assertEquals("PUBLIC", queryPost(postId).get("visibility"));

        BusinessException again = assertThrows(BusinessException.class, () -> postModerationService.softDelete(postId));
        assertEquals(ErrorCode.POST_NOT_FOUND, again.getErrorCode());

        BusinessException takedownDeleted =
                assertThrows(BusinessException.class, () -> postModerationService.takedown(postId));
        assertEquals(ErrorCode.POST_NOT_FOUND, takedownDeleted.getErrorCode());
    }

    @Test
    void tagSearch_countsPostsAndDeleteKeepsOtherAssociations() throws Exception {
        String tagSuffix = suffix();
        String javaName = "java_tag_" + tagSuffix;
        UUID alice = registerUser("mod_tag_");
        UUID first = createPost(alice, "tagged one " + tagSuffix, "PUBLISHED");
        UUID second = createPost(alice, "tagged two " + tagSuffix, "PUBLISHED");
        UUID javaTag = createTag(javaName);
        linkTag(first, javaTag);
        linkTag(second, javaTag);

        PageResult<TagSummary> found = tagModerationService.search(new TagAdminQuery(javaName, 1, 10));
        assertEquals(1, found.total());
        assertEquals(2L, found.items().get(0).postCount());

        tagModerationService.delete(javaTag);
        createdTagIds.remove(javaTag);
        assertEquals(0, countPostTags(javaTag));
        assertEquals(2, countPosts(alice));

        BusinessException deleteMissing =
                assertThrows(BusinessException.class, () -> tagModerationService.delete(javaTag));
        assertEquals(ErrorCode.TAG_NOT_FOUND, deleteMissing.getErrorCode());
    }

    @Test
    void moderationFullyIsolatesPrivatePostsAndPurePrivateTags() throws Exception {
        String tagSuffix = suffix();
        UUID alice = registerUser("mod_priv_");
        UUID publicPost = createPost(alice, "public story " + tagSuffix, "PUBLISHED");
        UUID privatePost = createPost(alice, "private diary " + tagSuffix, "PUBLISHED", "PRIVATE");
        String privateTagName = "priv_only_tag_" + tagSuffix;
        UUID privateTag = createTag(privateTagName);
        linkTag(privatePost, privateTag);

        // PRIVATE 作品在后台列表不可见：关键词只搜到公开作品
        PageResult<PostAdminSummary> byKeyword =
                postModerationService.search(new PostAdminQuery(null, tagSuffix, null, null, 1, 10));
        assertEquals(1, byKeyword.total());
        assertEquals(publicPost, byKeyword.items().get(0).postId());

        // 下架 / 恢复 / 删除对 PRIVATE 作品统一 30001，且不触碰其状态
        assertEquals(
                ErrorCode.POST_NOT_FOUND,
                assertThrows(BusinessException.class, () -> postModerationService.takedown(privatePost))
                        .getErrorCode());
        assertEquals(
                ErrorCode.POST_NOT_FOUND,
                assertThrows(BusinessException.class, () -> postModerationService.restore(privatePost))
                        .getErrorCode());
        assertEquals(
                ErrorCode.POST_NOT_FOUND,
                assertThrows(BusinessException.class, () -> postModerationService.softDelete(privatePost))
                        .getErrorCode());
        assertEquals("PUBLISHED", queryPost(privatePost).get("status"));
        assertEquals("PRIVATE", queryPost(privatePost).get("visibility"));

        // 仅被 PRIVATE 作品使用的标签不在后台暴露且拒绝删除
        PageResult<TagSummary> privateFound = tagModerationService.search(new TagAdminQuery(privateTagName, 1, 10));
        assertEquals(0, privateFound.total());
        assertEquals(
                ErrorCode.TAG_NOT_FOUND,
                assertThrows(BusinessException.class, () -> tagModerationService.delete(privateTag))
                        .getErrorCode());

        // 公开作品与私密作品共用同一标签时，后台只统计公开作品
        linkTag(publicPost, privateTag);
        PageResult<TagSummary> sharedFound = tagModerationService.search(new TagAdminQuery(privateTagName, 1, 10));
        assertEquals(1, sharedFound.total());
        assertEquals(1L, sharedFound.items().get(0).postCount());
    }

    @Test
    void softDelete_unbindsBoundMediaAssets() throws Exception {
        UUID alice = registerUser("mod_unbind_");
        UUID postId = createPost(alice, "unbind media " + suffix(), "PUBLISHED");
        UUID assetId = createBoundAsset(alice, postId);
        assertEquals(postId.toString(), boundPostIdOf(assetId));

        postModerationService.softDelete(postId);

        assertEquals("DELETED", queryPost(postId).get("status"));
        assertNull(boundPostIdOf(assetId), "后台逻辑删除应解绑媒体供孤儿清理任务回收 S3 对象");
    }

    private UUID createPost(UUID authorId, String title, String status) {
        return createPost(authorId, title, status, "PUBLIC");
    }

    private UUID createPost(UUID authorId, String title, String status, String visibility) {
        UUID postId = UuidV7Generator.generate();
        jdbcTemplate.update(
                """
                INSERT INTO posts (id, author_id, title, content, post_type, visibility, status, audit_status)
                VALUES (?::uuid, ?::uuid, ?, ?, 'TEXT', ?, ?, 'PENDING_AI')
                """,
                postId.toString(),
                authorId.toString(),
                title,
                "content of " + title,
                visibility,
                status);
        createdPostIds.add(postId);
        return postId;
    }

    private UUID createBoundAsset(UUID uploaderId, UUID postId) {
        UUID assetId = UuidV7Generator.generate();
        jdbcTemplate.update(
                """
                INSERT INTO media_assets (id, uploader_id, media_type, object_key, play_mode, transcode_status, uploaded_at, sort_order, post_id)
                VALUES (?::uuid, ?::uuid, 'IMAGE', ?, 'IMAGE', 'READY', now(), 0, ?::uuid)
                """,
                assetId.toString(),
                uploaderId.toString(),
                "media/" + assetId + "/original.jpg",
                postId.toString());
        createdAssetIds.add(assetId);
        return assetId;
    }

    private String boundPostIdOf(UUID assetId) {
        return jdbcTemplate.queryForObject(
                "SELECT post_id::text FROM media_assets WHERE id = ?::uuid", String.class, assetId.toString());
    }

    private UUID createTag(String name) {
        UUID tagId = UuidV7Generator.generate();
        jdbcTemplate.update("INSERT INTO tags (id, name) VALUES (?::uuid, ?)", tagId.toString(), name);
        createdTagIds.add(tagId);
        return tagId;
    }

    private void linkTag(UUID postId, UUID tagId) {
        jdbcTemplate.update(
                "INSERT INTO post_tags (id, post_id, tag_id) VALUES (?::uuid, ?::uuid, ?::uuid)",
                UuidV7Generator.generate().toString(),
                postId.toString(),
                tagId.toString());
    }

    private Map<String, Object> queryPost(UUID postId) {
        return jdbcTemplate.queryForMap("SELECT status, visibility FROM posts WHERE id = ?", postId);
    }

    private int countPostTags(UUID tagId) {
        Integer rows =
                jdbcTemplate.queryForObject("SELECT COUNT(*) FROM post_tags WHERE tag_id = ?", Integer.class, tagId);
        return rows == null ? 0 : rows;
    }

    private int countPosts(UUID authorId) {
        Integer rows =
                jdbcTemplate.queryForObject("SELECT COUNT(*) FROM posts WHERE author_id = ?", Integer.class, authorId);
        return rows == null ? 0 : rows;
    }

    private UUID registerUser(String usernamePrefix) throws Exception {
        String username = usernamePrefix + suffix();
        String email = username + "@landfall.dev";
        MvcResult result = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                Map.of("username", username, "email", email, "password", "Pass123456"))))
                .andReturn();
        UUID userId = UUID.fromString(objectMapper
                .readTree(result.getResponse().getContentAsString())
                .at("/data/userId")
                .asText());
        createdUserIds.add(userId);
        return userId;
    }

    private static String suffix() {
        return UuidV7Generator.generate().toString().replace("-", "").substring(24);
    }
}
