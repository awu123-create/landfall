package com.landfall.module.interaction.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
import org.springframework.test.web.servlet.ResultActions;

@AutoConfigureMockMvc
class PostRatingCommentIT extends AbstractIntegrationTest {

    private static final String TOKEN_REGEX = "^[A-Za-z0-9_-]{43}$";

    private final MockMvc mockMvc;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbcTemplate;
    private final List<UUID> createdUserIds = new ArrayList<>();

    @Autowired
    PostRatingCommentIT(MockMvc mockMvc, ObjectMapper objectMapper, JdbcTemplate jdbcTemplate) {
        this.mockMvc = mockMvc;
        this.objectMapper = objectMapper;
        this.jdbcTemplate = jdbcTemplate;
    }

    @AfterEach
    void cleanupCreatedData() {
        for (UUID userId : createdUserIds) {
            jdbcTemplate.update("DELETE FROM posts WHERE author_id = ?", userId);
            jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", userId);
        }
        createdUserIds.clear();
    }

    @Test
    void authorCannotRateOwnPost() throws Exception {
        UUID authorId = registerUser("rate_self_");
        UUID postId = createTextPost(authorId);
        String token = login(accountOf(authorId));

        mockMvc.perform(put("/api/v1/posts/{postId}/rating", postId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("score", 5))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));
    }

    @Test
    void ratingIsUpsertedAndPostAggregatesStayInSync() throws Exception {
        UUID authorId = registerUser("rate_author_");
        UUID viewerId = registerUser("rate_viewer_");
        UUID postId = createTextPost(authorId);
        String token = login(accountOf(viewerId));

        rate(token, postId, 5)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.myScore").value(5))
                .andExpect(jsonPath("$.data.count").value(1))
                .andExpect(jsonPath("$.data.avg").value(5.0));

        // 改分：记录仍只有一条，均分跟着变
        rate(token, postId, 3)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.myScore").value(3))
                .andExpect(jsonPath("$.data.count").value(1))
                .andExpect(jsonPath("$.data.avg").value(3.0));

        assertEquals(1, count("SELECT COUNT(*) FROM post_ratings WHERE post_id = ?", postId));
        assertEquals(3, count("SELECT rating_sum FROM posts WHERE id = ?", postId));
        assertEquals(1, count("SELECT rating_count FROM posts WHERE id = ?", postId));
    }

    @Test
    void ratingOutOfRangeIsRejectedWith40002() throws Exception {
        UUID authorId = registerUser("rate_range_");
        UUID viewerId = registerUser("rate_range_v_");
        UUID postId = createTextPost(authorId);
        String token = login(accountOf(viewerId));

        rate(token, postId, 6)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40002));
    }

    @Test
    void twoLevelCommentsKeepRootAndReplyLinksAndCounter() throws Exception {
        UUID authorId = registerUser("cmt_author_");
        UUID viewerId = registerUser("cmt_viewer_");
        UUID postId = createTextPost(authorId);
        String token = login(accountOf(viewerId));

        MvcResult rootResult = comment(token, postId, null, "第一条一级评论")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.rootId").doesNotExist())
                .andReturn();
        UUID rootId = UUID.fromString(objectMapper
                .readTree(rootResult.getResponse().getContentAsString())
                .at("/data/commentId")
                .asText());
        String rootNickname = objectMapper
                .readTree(rootResult.getResponse().getContentAsString())
                .at("/data/nickname")
                .asText();

        String authorToken = login(accountOf(authorId));
        comment(authorToken, postId, rootId, "跨用户回复第一条")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.rootId").value(rootId.toString()))
                .andExpect(jsonPath("$.data.replyToNickname").value(rootNickname));

        // 一级评论分页带回复数，展开后能拿到回复
        mockMvc.perform(get("/api/v1/public/posts/{postId}/comments", postId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].replyCount").value(1));
        mockMvc.perform(get("/api/v1/public/posts/{postId}/comments", postId).param("rootId", rootId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1));

        assertEquals(2, count("SELECT comment_count FROM posts WHERE id = ?", postId));

        // 回复必须挂在同一作品下
        UUID otherPost = createTextPost(authorId);
        comment(token, otherPost, rootId, "跨作品回复")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40003));

        mockMvc.perform(delete("/api/v1/comments/{commentId}", rootId).header(HttpHeaders.AUTHORIZATION, bearer(token)))
                .andExpect(status().isOk());
        // 根评论转 DELETED 后自身退出公开计数，其子回复因根不可见也一并退出：2 -> 0 而非旧 bug 的 1
        assertEquals(0, count("SELECT comment_count FROM posts WHERE id = ?", postId));
    }

    @Test
    void batchInteractionStatesAndMyCollectionsReflectRealWrites() throws Exception {
        UUID authorId = registerUser("batch_author_");
        UUID viewerId = registerUser("batch_viewer_");
        UUID postId = createTextPost(authorId);
        String token = login(accountOf(viewerId));

        mockMvc.perform(post("/api/v1/posts/{postId}/likes", postId).header(HttpHeaders.AUTHORIZATION, bearer(token)))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/posts/{postId}/collects", postId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(token)))
                .andExpect(status().isOk());

        // 批量互动状态：一次查询拿到 liked / collected 与计数
        mockMvc.perform(get("/api/v1/public/posts/interaction-states")
                        .param("postIds", postId.toString())
                        .header(HttpHeaders.AUTHORIZATION, bearer(token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].postId").value(postId.toString()))
                .andExpect(jsonPath("$.data[0].liked").value(true))
                .andExpect(jsonPath("$.data[0].collected").value(true))
                .andExpect(jsonPath("$.data[0].likeCount").value(1))
                .andExpect(jsonPath("$.data[0].collectCount").value(1));

        // 我的收藏：只返回本人收藏的作品
        mockMvc.perform(get("/api/v1/me/collections").header(HttpHeaders.AUTHORIZATION, bearer(token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].postId").value(postId.toString()));

        // 取消收藏后从「我的收藏」消失
        mockMvc.perform(delete("/api/v1/posts/{postId}/collects", postId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(token)))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/me/collections").header(HttpHeaders.AUTHORIZATION, bearer(token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0));
    }

    private ResultActions rate(String token, UUID postId, int score) throws Exception {
        return mockMvc.perform(put("/api/v1/posts/{postId}/rating", postId)
                .header(HttpHeaders.AUTHORIZATION, bearer(token))
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("score", score))));
    }

    private ResultActions comment(String token, UUID postId, UUID parentId, String content) throws Exception {
        Map<String, Object> body = parentId == null
                ? Map.of("content", content)
                : Map.of("parentId", parentId.toString(), "content", content);
        return mockMvc.perform(post("/api/v1/posts/{postId}/comments", postId)
                .header(HttpHeaders.AUTHORIZATION, bearer(token))
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body)));
    }

    private UUID createTextPost(UUID authorId) {
        UUID postId = UuidV7Generator.generate();
        jdbcTemplate.update(
                """
                INSERT INTO posts (id, author_id, title, content, post_type, visibility, status, audit_status)
                VALUES (?, ?, ?, ?, 'TEXT', 'PUBLIC', 'PUBLISHED', 'AI_PASSED')
                """,
                postId,
                authorId,
                "评分评论测试作品",
                "用于验证评分与两级评论的纯文本正文。");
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

    private int count(String sql, Object... args) {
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
