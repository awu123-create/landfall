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

/** 评论点赞、最热排序、举报与可见性拦截（V012）。 */
@AutoConfigureMockMvc
class CommentLikesReportsIT extends AbstractIntegrationTest {

    private static final String TOKEN_REGEX = "^[A-Za-z0-9_-]{43}$";

    private final MockMvc mockMvc;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbcTemplate;
    private final List<UUID> createdUserIds = new ArrayList<>();

    @Autowired
    CommentLikesReportsIT(MockMvc mockMvc, ObjectMapper objectMapper, JdbcTemplate jdbcTemplate) {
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
    void likeIsIdempotentAndHotSortPutsMostLikedRootFirst() throws Exception {
        UUID authorId = registerUser("cl_author_");
        UUID firstUserId = registerUser("cl_u1_");
        UUID secondUserId = registerUser("cl_u2_");
        UUID postId = createTextPost(authorId);
        String firstToken = login(accountOf(firstUserId));
        String secondToken = login(accountOf(secondUserId));
        String authorToken = login(accountOf(authorId));

        UUID olderRoot = createComment(firstToken, postId, "较早的评论");
        UUID newerRoot = createComment(secondToken, postId, "较新的评论");

        // u2 重复点赞较早的评论两次：幂等，只加一次计数
        like(secondToken, olderRoot)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.likeCount").value(1))
                .andExpect(jsonPath("$.data.liked").value(true));
        like(secondToken, olderRoot)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.likeCount").value(1));
        assertEquals(1, count("SELECT COUNT(*) FROM comment_likes WHERE comment_id = ?", olderRoot));

        // 作者再赞一次较早的评论 → 2 个赞；较新的评论被 u1 赞 → 1 个赞
        like(authorToken, olderRoot).andExpect(status().isOk());
        like(firstToken, newerRoot).andExpect(status().isOk());

        // 默认 LATEST：时间倒序，较新的在前
        mockMvc.perform(get("/api/v1/public/posts/{postId}/comments", postId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(secondToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].commentId").value(newerRoot.toString()))
                .andExpect(jsonPath("$.data.items[0].likeCount").value(1))
                .andExpect(jsonPath("$.data.items[0].liked").value(false))
                .andExpect(jsonPath("$.data.items[1].commentId").value(olderRoot.toString()))
                .andExpect(jsonPath("$.data.items[1].likeCount").value(2))
                .andExpect(jsonPath("$.data.items[1].liked").value(true));

        // HOT：点赞数倒序，较早的那条 2 赞排第一
        mockMvc.perform(get("/api/v1/public/posts/{postId}/comments", postId)
                        .param("sort", "HOT")
                        .header(HttpHeaders.AUTHORIZATION, bearer(secondToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].commentId").value(olderRoot.toString()))
                .andExpect(jsonPath("$.data.items[0].liked").value(true))
                .andExpect(jsonPath("$.data.items[1].commentId").value(newerRoot.toString()));

        // 游客可见计数但 liked 恒为 false
        mockMvc.perform(get("/api/v1/public/posts/{postId}/comments", postId).param("sort", "HOT"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].likeCount").value(2))
                .andExpect(jsonPath("$.data.items[0].liked").value(false));

        // 取消点赞：计数回退，重复取消幂等
        unlike(secondToken, olderRoot)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.likeCount").value(1))
                .andExpect(jsonPath("$.data.liked").value(false));
        unlike(secondToken, olderRoot)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.likeCount").value(1));

        // 非法 sort 参数返回 10400
        mockMvc.perform(get("/api/v1/public/posts/{postId}/comments", postId).param("sort", "RANDOM"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(10400));
    }

    @Test
    void reportIsIdempotentAndCannotReportOwnComment() throws Exception {
        UUID authorId = registerUser("cl_rauthor_");
        UUID commenterId = registerUser("cl_rc1_");
        UUID reporterId = registerUser("cl_rc2_");
        UUID postId = createTextPost(authorId);
        String commenterToken = login(accountOf(commenterId));
        String reporterToken = login(accountOf(reporterId));

        UUID commentId = createComment(commenterToken, postId, "被举报的评论");

        // 举报成功并计数；重复举报幂等
        report(reporterToken, commentId, "广告引流").andExpect(status().isOk());
        report(reporterToken, commentId, "重复举报").andExpect(status().isOk());
        assertEquals(1, count("SELECT report_count FROM comments WHERE id = ?", commentId));
        assertEquals(1, count("SELECT COUNT(*) FROM comment_reports WHERE comment_id = ?", commentId));

        // 不能举报自己的评论
        report(commenterToken, commentId, "自己的评论")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40004));

        // 空原因被参数校验拦截
        report(reporterToken, commentId, "   ").andExpect(status().isBadRequest());
        assertEquals(1, count("SELECT report_count FROM comments WHERE id = ?", commentId));
    }

    @Test
    void privatePostAndHiddenCommentBlockLikesAndReports() throws Exception {
        UUID authorId = registerUser("cl_vauthor_");
        UUID commenterId = registerUser("cl_vc1_");
        UUID viewerId = registerUser("cl_vc2_");
        UUID postId = createTextPost(authorId);
        String commenterToken = login(accountOf(commenterId));
        String viewerToken = login(accountOf(viewerId));

        UUID commentId = createComment(commenterToken, postId, "可见性测试评论");

        // 作者把作品改私密：非作者点赞/举报评论统一 404 / 30001
        jdbcTemplate.update("UPDATE posts SET visibility = 'PRIVATE' WHERE id = ?", postId);
        like(viewerToken, commentId)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30001));
        report(viewerToken, commentId, "看不到的评论")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30001));
        assertEquals(0, count("SELECT like_count FROM comments WHERE id = ?", commentId));
        assertEquals(0, count("SELECT report_count FROM comments WHERE id = ?", commentId));

        // 恢复公开，但评论被软隐藏：他人仍不能点赞/举报（400 / 40003）
        jdbcTemplate.update("UPDATE posts SET visibility = 'PUBLIC' WHERE id = ?", postId);
        jdbcTemplate.update("UPDATE comments SET status = 'SHADOW_HIDDEN' WHERE id = ?", commentId);
        like(viewerToken, commentId)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40003));
        report(viewerToken, commentId, "软隐藏评论")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40003));
        assertEquals(0, count("SELECT like_count FROM comments WHERE id = ?", commentId));

        // 评论不存在同样 40003
        like(viewerToken, UuidV7Generator.generate())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40003));
    }

    private ResultActions like(String token, UUID commentId) throws Exception {
        return mockMvc.perform(
                post("/api/v1/comments/{commentId}/likes", commentId).header(HttpHeaders.AUTHORIZATION, bearer(token)));
    }

    private ResultActions unlike(String token, UUID commentId) throws Exception {
        return mockMvc.perform(delete("/api/v1/comments/{commentId}/likes", commentId)
                .header(HttpHeaders.AUTHORIZATION, bearer(token)));
    }

    private ResultActions report(String token, UUID commentId, String reason) throws Exception {
        return mockMvc.perform(post("/api/v1/comments/{commentId}/reports", commentId)
                .header(HttpHeaders.AUTHORIZATION, bearer(token))
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("reason", reason))));
    }

    private UUID createComment(String token, UUID postId, String content) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/posts/{postId}/comments", postId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("content", content))))
                .andExpect(status().isOk())
                .andReturn();
        return UUID.fromString(objectMapper
                .readTree(result.getResponse().getContentAsString())
                .at("/data/commentId")
                .asText());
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
                "评论点赞举报测试作品",
                "用于验证评论点赞、最热排序与举报的纯文本正文。");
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
