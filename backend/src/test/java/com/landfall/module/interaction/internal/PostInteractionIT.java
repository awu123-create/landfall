package com.landfall.module.interaction.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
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
import org.springframework.test.web.servlet.ResultActions;

@AutoConfigureMockMvc
class PostInteractionIT extends AbstractIntegrationTest {

    private static final String TOKEN_REGEX = "^[A-Za-z0-9_-]{43}$";

    private final MockMvc mockMvc;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbcTemplate;
    private final List<UUID> createdUserIds = new ArrayList<>();

    @Autowired
    PostInteractionIT(MockMvc mockMvc, ObjectMapper objectMapper, JdbcTemplate jdbcTemplate) {
        this.mockMvc = mockMvc;
        this.objectMapper = objectMapper;
        this.jdbcTemplate = jdbcTemplate;
    }

    @AfterEach
    void cleanupCreatedData() {
        for (UUID userId : createdUserIds) {
            // posts.author_id 为 ON DELETE RESTRICT：先删作品再删用户
            jdbcTemplate.update("DELETE FROM posts WHERE author_id = ?", userId);
            jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", userId);
        }
        createdUserIds.clear();
    }

    @Test
    void likeAndCollectRequireLogin() throws Exception {
        UUID postId = UuidV7Generator.generate();
        mockMvc.perform(post("/api/v1/posts/{postId}/likes", postId))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(20001));
        mockMvc.perform(delete("/api/v1/posts/{postId}/likes", postId))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(20001));
        mockMvc.perform(post("/api/v1/posts/{postId}/collects", postId))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(20001));
        mockMvc.perform(delete("/api/v1/posts/{postId}/collects", postId))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(20001));
    }

    @Test
    void likingMissingPostIsRejectedWith30001() throws Exception {
        UUID userId = registerUser("like_missing_");
        String token = login(accountOf(userId));

        likeJson(token, UuidV7Generator.generate())
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30001));
        collectJson(token, UuidV7Generator.generate())
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30001));
    }

    @Test
    void guestCanReadInteractionStateOfViewablePost() throws Exception {
        UUID authorId = registerUser("guest_author_");
        UUID postId = createTextPost(authorId);
        mockMvc.perform(get("/api/v1/public/posts/{postId}/interaction", postId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.liked").value(false))
                .andExpect(jsonPath("$.data.collected").value(false))
                .andExpect(jsonPath("$.data.likeCount").value(0))
                .andExpect(jsonPath("$.data.collectCount").value(0));

        // 不可见或不存在作品统一 30001，防借响应计数探测私密帖
        mockMvc.perform(get("/api/v1/public/posts/{postId}/interaction", UuidV7Generator.generate()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30001));
    }

    @Test
    void likeIsIdempotentAndKeepsPostCounterInSync() throws Exception {
        UUID authorId = registerUser("like_author_");
        UUID viewerId = registerUser("like_viewer_");
        UUID postId = createTextPost(authorId);
        String token = login(accountOf(viewerId));

        likeJson(token, postId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.liked").value(true))
                .andExpect(jsonPath("$.data.likeCount").value(1));
        // 连点/网络重试幂等：不新增记录，计数不重复增长
        likeJson(token, postId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.liked").value(true))
                .andExpect(jsonPath("$.data.likeCount").value(1));

        assertEquals(1, countRows("SELECT COUNT(*) FROM post_likes WHERE post_id = ?", postId));
        assertEquals(1, countRows("SELECT like_count FROM posts WHERE id = ?", postId));
    }

    @Test
    void unlikeAndUncollectAreIdempotentAndRollCountersBack() throws Exception {
        UUID authorId = registerUser("undo_author_");
        UUID viewerId = registerUser("undo_viewer_");
        UUID postId = createTextPost(authorId);
        String token = login(accountOf(viewerId));

        likeJson(token, postId).andExpect(status().isOk());
        collectJson(token, postId).andExpect(status().isOk());

        unlikeJson(token, postId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.liked").value(false))
                .andExpect(jsonPath("$.data.likeCount").value(0));
        uncollectJson(token, postId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.collected").value(false))
                .andExpect(jsonPath("$.data.collectCount").value(0));

        // 未点赞/未收藏时重复取消同样幂等成功，计数不出现负数
        unlikeJson(token, postId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.likeCount").value(0));
        uncollectJson(token, postId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.collectCount").value(0));
        assertEquals(0, countRows("SELECT like_count FROM posts WHERE id = ?", postId));
        assertEquals(0, countRows("SELECT collect_count FROM posts WHERE id = ?", postId));
    }

    @Test
    void interactionTablesKeepUniqueConstraintsAndIndexes() {
        assertEquals(
                1,
                countRows(
                        """
                        SELECT COUNT(*) FROM pg_constraint
                        WHERE conname = 'uk_post_likes_post_user' AND contype = 'u'
                        """));
        assertEquals(
                1,
                countRows(
                        """
                        SELECT COUNT(*) FROM pg_constraint
                        WHERE conname = 'uk_post_collects_post_user' AND contype = 'u'
                        """));
        assertEquals(
                1,
                countRows(
                        """
                        SELECT COUNT(*) FROM pg_indexes
                        WHERE tablename = 'post_likes' AND indexname = 'idx_post_likes_user'
                        """));
        assertEquals(
                1,
                countRows(
                        """
                        SELECT COUNT(*) FROM pg_indexes
                        WHERE tablename = 'post_collects' AND indexname = 'idx_post_collects_user'
                        """));
    }

    private ResultActions likeJson(String token, UUID postId) throws Exception {
        return mockMvc.perform(
                post("/api/v1/posts/{postId}/likes", postId).header(HttpHeaders.AUTHORIZATION, bearer(token)));
    }

    private ResultActions unlikeJson(String token, UUID postId) throws Exception {
        return mockMvc.perform(
                delete("/api/v1/posts/{postId}/likes", postId).header(HttpHeaders.AUTHORIZATION, bearer(token)));
    }

    private ResultActions collectJson(String token, UUID postId) throws Exception {
        return mockMvc.perform(
                post("/api/v1/posts/{postId}/collects", postId).header(HttpHeaders.AUTHORIZATION, bearer(token)));
    }

    private ResultActions uncollectJson(String token, UUID postId) throws Exception {
        return mockMvc.perform(
                delete("/api/v1/posts/{postId}/collects", postId).header(HttpHeaders.AUTHORIZATION, bearer(token)));
    }

    /** 直接落一条纯文本作品，用于验证点赞/收藏与 posts 计数字段的一致性。 */
    private UUID createTextPost(UUID authorId) {
        UUID postId = UuidV7Generator.generate();
        jdbcTemplate.update(
                """
                INSERT INTO posts (id, author_id, title, content, post_type, visibility, status, audit_status)
                VALUES (?, ?, ?, ?, 'TEXT', 'PUBLIC', 'PUBLISHED', 'AI_PASSED')
                """,
                postId,
                authorId,
                "互动计数测试作品",
                "用于验证点赞与收藏写入的纯文本正文。");
        return postId;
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
                .andExpect(jsonPath("$.data.token", org.hamcrest.Matchers.matchesPattern(TOKEN_REGEX)))
                .andReturn();
        return objectMapper
                .readTree(result.getResponse().getContentAsString())
                .at("/data/token")
                .asText();
    }

    private String accountOf(UUID userId) {
        return jdbcTemplate.queryForObject("SELECT username FROM sys_user WHERE id = ?", String.class, userId);
    }

    private int countRows(String sql, Object... args) {
        Integer rows = jdbcTemplate.queryForObject(sql, Integer.class, args);
        return rows == null ? 0 : rows;
    }

    private static String bearer(String token) {
        return "Bearer " + token;
    }

    private static String suffix() {
        return UuidV7Generator.generate().toString().replace("-", "").substring(24);
    }
}
