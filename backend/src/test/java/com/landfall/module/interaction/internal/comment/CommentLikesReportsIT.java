package com.landfall.module.interaction.internal.comment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.landfall.common.id.UuidV7Generator;
import com.landfall.support.AbstractIntegrationTest;
import com.landfall.support.BusinessApiFixture;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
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

/** 评论点赞、取消赞、举报统一准入矩阵、并发锁序与最热排序（V012）。 */
@AutoConfigureMockMvc
class CommentLikesReportsIT extends AbstractIntegrationTest {

    private static final String TOKEN_REGEX = "^[A-Za-z0-9_-]{43}$";
    private static final int AWAIT_SECONDS = 30;

    private final MockMvc mockMvc;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbcTemplate;
    private final BusinessApiFixture fixture;
    private final List<UUID> createdUserIds = new ArrayList<>();

    @Autowired
    CommentLikesReportsIT(MockMvc mockMvc, ObjectMapper objectMapper, JdbcTemplate jdbcTemplate) {
        this.mockMvc = mockMvc;
        this.objectMapper = objectMapper;
        this.jdbcTemplate = jdbcTemplate;
        this.fixture = new BusinessApiFixture(mockMvc, objectMapper, jdbcTemplate);
    }

    @AfterEach
    void cleanupCreatedData() {
        for (UUID userId : createdUserIds) {
            jdbcTemplate.update("DELETE FROM posts WHERE author_id = ?", userId);
            jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", userId);
        }
        createdUserIds.clear();
        fixture.cleanup();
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
    void reportIsIdempotentAndCannotReportOwnNormalComment() throws Exception {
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

        // 不能举报自己的正常评论
        report(commenterToken, commentId, "自己的评论")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40004));

        // 空原因被参数校验拦截
        report(reporterToken, commentId, "   ").andExpect(status().isBadRequest());
        assertEquals(1, count("SELECT report_count FROM comments WHERE id = ?", commentId));
    }

    @Test
    void engagementMatrixReturnsUnifiedNotFoundAndLeavesDetailsAndCountersUntouched() throws Exception {
        UUID authorId = registerUser("cl_gate_author_");
        UUID commenterId = registerUser("cl_gate_commenter_");
        UUID viewerId = registerUser("cl_gate_viewer_");
        String authorToken = login(accountOf(authorId));
        String commenterToken = login(accountOf(commenterId));
        String viewerToken = login(accountOf(viewerId));

        // 1. 评论不存在：三个入口统一 404 / 30001
        UUID missingCommentId = UuidV7Generator.generate();
        like(viewerToken, missingCommentId)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30001));
        unlike(viewerToken, missingCommentId)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30001));
        report(viewerToken, missingCommentId, "不存在的评论")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30001));

        // 2. PRIVATE 作品：非作者不可互动
        UUID privatePost =
                fixture.createPostWithState(authorId, "私密评论互动", "正文", "PRIVATE", "PUBLISHED", List.of(), List.of());
        UUID privateComment = createComment(authorToken, privatePost, "私密作品下的评论");
        assertDeniedAndUnchanged(viewerToken, privateComment, "私密作品评论");

        // 3. FRIENDS 作品且非互关好友
        UUID friendsPost =
                fixture.createPostWithState(authorId, "好友评论互动", "正文", "FRIENDS", "PUBLISHED", List.of(), List.of());
        UUID friendsComment = createComment(authorToken, friendsPost, "好友作品下的评论");
        assertDeniedAndUnchanged(viewerToken, friendsComment, "非互关好友作品评论");

        // 4. 作品下架：连评论作者本人也不可互动
        UUID takedownPost = createTextPost(authorId);
        UUID takedownComment = createComment(commenterToken, takedownPost, "下架作品下的评论");
        fixture.takedownPostAsAdmin(takedownPost);
        assertDeniedAndUnchanged(viewerToken, takedownComment, "下架作品评论-路人");
        assertDeniedAndUnchanged(commenterToken, takedownComment, "下架作品评论-评论作者");

        // 5. 作品删除：作者与路人均统一 404 / 30001
        UUID deletedPost = createTextPost(authorId);
        UUID deletedPostComment = createComment(commenterToken, deletedPost, "已删作品下的评论");
        fixture.deletePost(authorToken, deletedPost);
        assertDeniedAndUnchanged(viewerToken, deletedPostComment, "已删作品评论-路人");
        assertDeniedAndUnchanged(authorToken, deletedPostComment, "已删作品评论-作品作者");

        // 6. 目标评论 SHADOW_HIDDEN（含作者本人）与既有明细保持不变
        UUID publicPost = createTextPost(authorId);
        UUID hiddenTarget = createComment(commenterToken, publicPost, "软隐藏目标评论");
        like(viewerToken, hiddenTarget).andExpect(status().isOk());
        jdbcTemplate.update("UPDATE comments SET status = 'SHADOW_HIDDEN' WHERE id = ?", hiddenTarget);
        assertDeniedAndUnchanged(viewerToken, hiddenTarget, "软隐藏目标-他人(取消赞也不得删既有明细)");
        assertDeniedAndUnchanged(commenterToken, hiddenTarget, "软隐藏目标-作者本人");
        // 软删作者自己的隐藏评论不能举报自己（资源可互动判定先于自举报）
        report(commenterToken, hiddenTarget, "隐藏自举报")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30001));

        // 7. 目标评论 TAKEDOWN（含作者本人）与 DELETED
        UUID takedownCommentTarget = createComment(commenterToken, publicPost, "被下架目标评论");
        jdbcTemplate.update("UPDATE comments SET status = 'TAKEDOWN' WHERE id = ?", takedownCommentTarget);
        assertDeniedAndUnchanged(viewerToken, takedownCommentTarget, "下架目标-他人");
        assertDeniedAndUnchanged(commenterToken, takedownCommentTarget, "下架目标-作者本人");

        UUID deletedTarget = createComment(commenterToken, publicPost, "已删除目标评论");
        mockMvc.perform(delete("/api/v1/comments/{commentId}", deletedTarget)
                        .header(HttpHeaders.AUTHORIZATION, bearer(commenterToken)))
                .andExpect(status().isOk());
        assertDeniedAndUnchanged(viewerToken, deletedTarget, "已删除目标-他人");

        // 8. 所属根评论非 NORMAL：即使回复本身 NORMAL 也统一拒绝
        UUID hiddenRoot = createComment(commenterToken, publicPost, "被下架根评论");
        UUID replyUnderHiddenRoot = createComment(authorToken, publicPost, hiddenRoot, "挂在被下架根下的正常回复");
        jdbcTemplate.update("UPDATE comments SET status = 'SHADOW_HIDDEN' WHERE id = ?", hiddenRoot);
        assertDeniedAndUnchanged(viewerToken, replyUnderHiddenRoot, "根评论软隐藏-回复");
        assertDeniedAndUnchanged(authorToken, replyUnderHiddenRoot, "根评论软隐藏-回复作者");

        // 9. 根评论必须属于同一作品：回复挂在另一作品的正常根评论下（parent/root 自洽）也不可互动
        UUID otherPost = createTextPost(authorId);
        UUID foreignRoot = createComment(commenterToken, otherPost, "另一作品的根评论");
        UUID crossPostReply = createComment(commenterToken, otherPost, foreignRoot, "跨作品根关联的回复");
        jdbcTemplate.update("UPDATE comments SET post_id = ? WHERE id = ?", publicPost, crossPostReply);
        assertDeniedAndUnchanged(viewerToken, crossPostReply, "跨作品根评论");
    }

    @Test
    void concurrentPostTakedownAndCommentWritesKeepCountersExactWithoutDeadlock() throws Exception {
        String adminToken = login("admin", "Admin123456");
        UUID authorId = registerUser("cl_conc_author_");
        UUID commenterId = registerUser("cl_conc_commenter_");
        UUID postId = createTextPost(authorId);
        String commenterToken = login(accountOf(commenterId));
        UUID commentId = createComment(commenterToken, postId, "并发下架与评论写目标");
        List<String> writerTokens = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            UUID writerId = registerUser("cl_conc_w" + i + "_");
            writerTokens.add(login(accountOf(writerId)));
        }

        // 预点赞：让并发阶段的取消赞线程真正命中明细删除与 like_count 扣减路径
        like(writerTokens.get(5), commentId).andExpect(status().isOk());

        List<MvcResult> results = runConcurrently(7, index -> {
            try {
                if (index == 6) {
                    return mockMvc.perform(post("/api/v1/admin/posts/{postId}/takedown", postId)
                                    .header(HttpHeaders.AUTHORIZATION, bearer(adminToken)))
                            .andReturn();
                }
                String token = writerTokens.get(index);
                if (index < 3) {
                    return like(token, commentId).andReturn();
                }
                if (index < 5) {
                    return report(token, commentId, "并发举报").andReturn();
                }
                return unlike(token, commentId).andReturn();
            } catch (Exception ex) {
                throw new RuntimeException(ex);
            }
        });

        for (MvcResult result : results) {
            assertAllowedWriteOrNotFound(result);
        }
        assertEquals(
                "TAKEDOWN", jdbcTemplate.queryForObject("SELECT status FROM posts WHERE id = ?", String.class, postId));
        assertCommentCountersMatchDetails(commentId);

        // 被下架后再写仍然统一 404 / 30001，不产生明细或计数漂移
        assertDeniedAndUnchanged(writerTokens.get(0), commentId, "下架后补写");
    }

    @Test
    void concurrentCommentGovernanceAndCommentWritesKeepCountersExactWithoutDeadlock() throws Exception {
        String adminToken = login("admin", "Admin123456");
        UUID authorId = registerUser("cl_gov_author_");
        UUID commenterId = registerUser("cl_gov_commenter_");
        UUID postId = createTextPost(authorId);
        String commenterToken = login(accountOf(commenterId));
        UUID commentId = createComment(commenterToken, postId, "并发治理与评论写目标");
        List<String> writerTokens = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            UUID writerId = registerUser("cl_gov_w" + i + "_");
            writerTokens.add(login(accountOf(writerId)));
        }

        // 预点赞：让并发阶段的取消赞线程真正命中明细删除与 like_count 扣减路径
        like(writerTokens.get(5), commentId).andExpect(status().isOk());

        List<MvcResult> results = runConcurrently(7, index -> {
            try {
                if (index == 6) {
                    return mockMvc.perform(post("/api/v1/admin/comments/{commentId}/takedown", commentId)
                                    .header(HttpHeaders.AUTHORIZATION, bearer(adminToken)))
                            .andReturn();
                }
                String token = writerTokens.get(index);
                if (index < 3) {
                    return like(token, commentId).andReturn();
                }
                if (index < 5) {
                    return report(token, commentId, "并发治理举报").andReturn();
                }
                return unlike(token, commentId).andReturn();
            } catch (Exception ex) {
                throw new RuntimeException(ex);
            }
        });

        for (MvcResult result : results) {
            assertAllowedWriteOrNotFound(result);
        }
        assertEquals(
                "TAKEDOWN",
                jdbcTemplate.queryForObject("SELECT status FROM comments WHERE id = ?", String.class, commentId));
        assertCommentCountersMatchDetails(commentId);

        assertDeniedAndUnchanged(writerTokens.get(0), commentId, "评论下架后补写");
    }

    private void assertDeniedAndUnchanged(String token, UUID commentId, String label) throws Exception {
        int likeCountBefore = count("SELECT like_count FROM comments WHERE id = ?", commentId);
        int reportCountBefore = count("SELECT report_count FROM comments WHERE id = ?", commentId);
        int likeRowsBefore = count("SELECT COUNT(*) FROM comment_likes WHERE comment_id = ?", commentId);
        int reportRowsBefore = count("SELECT COUNT(*) FROM comment_reports WHERE comment_id = ?", commentId);

        like(token, commentId)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30001));
        unlike(token, commentId)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30001));
        report(token, commentId, "越权举报")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30001));

        assertEquals(
                likeCountBefore,
                count("SELECT like_count FROM comments WHERE id = ?", commentId),
                label + " like_count");
        assertEquals(
                reportCountBefore,
                count("SELECT report_count FROM comments WHERE id = ?", commentId),
                label + " report_count");
        assertEquals(
                likeRowsBefore,
                count("SELECT COUNT(*) FROM comment_likes WHERE comment_id = ?", commentId),
                label + " like 明细");
        assertEquals(
                reportRowsBefore,
                count("SELECT COUNT(*) FROM comment_reports WHERE comment_id = ?", commentId),
                label + " report 明细");
    }

    private void assertAllowedWriteOrNotFound(MvcResult result) throws Exception {
        String body = result.getResponse().getContentAsString();
        assertFalse(body.contains("10500"), "并发写入不得返回系统错误: " + body);
        assertFalse(body.contains("40P01"), "并发写入不得出现死锁: " + body);
        int status = result.getResponse().getStatus();
        JsonNode json = objectMapper.readTree(body);
        if (status == 200) {
            assertEquals(0, json.path("code").asInt(), body);
        } else {
            assertTrue(status == 404, "并发写入仅允许成功或统一 404，实际 " + status + " body=" + body);
            assertEquals(30001, json.path("code").asInt(), body);
        }
    }

    private void assertCommentCountersMatchDetails(UUID commentId) {
        Map<String, Object> row =
                jdbcTemplate.queryForMap("SELECT like_count, report_count FROM comments WHERE id = ?", commentId);
        assertEquals(
                count("SELECT COUNT(*) FROM comment_likes WHERE comment_id = ?", commentId),
                ((Number) row.get("like_count")).intValue());
        assertEquals(
                count("SELECT COUNT(*) FROM comment_reports WHERE comment_id = ?", commentId),
                ((Number) row.get("report_count")).intValue());
        assertTrue(((Number) row.get("like_count")).intValue() >= 0);
        assertTrue(((Number) row.get("report_count")).intValue() >= 0);
    }

    private List<MvcResult> runConcurrently(int threads, java.util.function.IntFunction<MvcResult> action)
            throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        try {
            CountDownLatch ready = new CountDownLatch(threads);
            CountDownLatch start = new CountDownLatch(1);
            List<Future<MvcResult>> futures = new ArrayList<>(threads);
            for (int i = 0; i < threads; i++) {
                int index = i;
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    start.await();
                    return action.apply(index);
                }));
            }
            if (!ready.await(AWAIT_SECONDS, TimeUnit.SECONDS)) {
                throw new AssertionError("并发线程未能在超时内就绪");
            }
            start.countDown();
            List<MvcResult> results = new ArrayList<>(threads);
            for (Future<MvcResult> future : futures) {
                results.add(future.get(AWAIT_SECONDS, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            executor.shutdownNow();
        }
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
        return createComment(token, postId, null, content);
    }

    private UUID createComment(String token, UUID postId, UUID parentId, String content) throws Exception {
        Map<String, Object> body = parentId == null
                ? Map.of("content", content)
                : Map.of("parentId", parentId.toString(), "content", content);
        MvcResult result = mockMvc.perform(post("/api/v1/posts/{postId}/comments", postId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn();
        return UUID.fromString(objectMapper
                .readTree(result.getResponse().getContentAsString())
                .at("/data/commentId")
                .asText());
    }

    private UUID createTextPost(UUID authorId) throws Exception {
        return fixture.createPostWithState(
                authorId, "评论点赞举报测试作品", "用于验证评论点赞、最热排序与举报的纯文本正文。", "PUBLIC", "PUBLISHED", List.of(), List.of());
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
        return login(account, "Pass123456");
    }

    private String login(String account, String password) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("account", account, "password", password))))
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
