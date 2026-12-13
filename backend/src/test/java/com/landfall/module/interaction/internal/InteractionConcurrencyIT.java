package com.landfall.module.interaction.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.landfall.common.id.UuidV7Generator;
import com.landfall.support.AbstractIntegrationTest;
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

/**
 * 真实并发回归：多用户对同一新作品并发首次打分、同用户并发改分、并发重复删除同一评论，
 * 全部经 CountDownLatch 同步放行 + 带超时 Future.get，断言聚合计数与明细 100% 一致。
 */
@AutoConfigureMockMvc
class InteractionConcurrencyIT extends AbstractIntegrationTest {

    private static final int RATER_THREADS = 8;
    private static final int AWAIT_SECONDS = 30;

    private final MockMvc mockMvc;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbcTemplate;
    private final List<UUID> createdUserIds = new ArrayList<>();
    private final List<UUID> createdPostIds = new ArrayList<>();

    @Autowired
    InteractionConcurrencyIT(MockMvc mockMvc, ObjectMapper objectMapper, JdbcTemplate jdbcTemplate) {
        this.mockMvc = mockMvc;
        this.objectMapper = objectMapper;
        this.jdbcTemplate = jdbcTemplate;
    }

    @AfterEach
    void cleanupCreatedData() {
        for (UUID postId : createdPostIds) {
            jdbcTemplate.update("DELETE FROM comments WHERE post_id = ?", postId);
            jdbcTemplate.update("DELETE FROM post_likes WHERE post_id = ?", postId);
            jdbcTemplate.update("DELETE FROM post_collects WHERE post_id = ?", postId);
            jdbcTemplate.update("DELETE FROM post_ratings WHERE post_id = ?", postId);
            jdbcTemplate.update("DELETE FROM posts WHERE id = ?", postId);
        }
        for (UUID userId : createdUserIds) {
            jdbcTemplate.update("DELETE FROM user_follows WHERE follower_id = ? OR followee_id = ?", userId, userId);
            jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", userId);
        }
        createdPostIds.clear();
        createdUserIds.clear();
    }

    @Test
    void concurrentFirstTimeRatingsOnFreshPostKeepAggregatesExact() throws Exception {
        UUID author = registerUser("race_author_");
        UUID postId = insertPost(author);
        List<UUID> raters = new ArrayList<>(RATER_THREADS);
        List<String> tokens = new ArrayList<>(RATER_THREADS);
        for (int i = 0; i < RATER_THREADS; i++) {
            UUID rater = registerUser("race_rater_" + i + "_");
            raters.add(rater);
            tokens.add(login(accountOf(rater)));
        }

        // 8 个用户同时给同一新作品首次打分：总人数 8、总分 32（5/3 交替）、均分 4.00 精确一致
        runConcurrently(RATER_THREADS, index -> {
            try {
                int score = index % 2 == 0 ? 5 : 3;
                return mockMvc.perform(put("/api/v1/posts/{postId}/rating", postId)
                                .header(HttpHeaders.AUTHORIZATION, bearer(tokens.get(index)))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(Map.of("score", score))))
                        .andExpect(status().isOk())
                        .andReturn();
            } catch (Exception ex) {
                throw new RuntimeException(ex);
            }
        });

        Map<String, Object> aggregate =
                jdbcTemplate.queryForMap("SELECT rating_sum, rating_count, rating_avg FROM posts WHERE id = ?", postId);
        assertThat(((Number) aggregate.get("rating_count")).longValue()).isEqualTo(RATER_THREADS);
        assertThat(((Number) aggregate.get("rating_sum")).longValue()).isEqualTo(32L);
        assertThat(((java.math.BigDecimal) aggregate.get("rating_avg")).doubleValue())
                .isEqualTo(4.0);
        assertThat(count("SELECT COUNT(*) FROM post_ratings WHERE post_id = ?", postId))
                .isEqualTo(RATER_THREADS);

        // 同一用户并发改分：明细仍只保留一条，最终分数为并发写入之一且聚合与明细一致
        String selfToken = tokens.get(0);
        runConcurrently(4, ignored -> {
            try {
                return mockMvc.perform(put("/api/v1/posts/{postId}/rating", postId)
                                .header(HttpHeaders.AUTHORIZATION, bearer(selfToken))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(Map.of("score", 5))))
                        .andExpect(status().isOk())
                        .andReturn();
            } catch (Exception ex) {
                throw new RuntimeException(ex);
            }
        });
        Map<String, Object> detail = jdbcTemplate.queryForMap(
                "SELECT SUM(score) AS sum_score, COUNT(*) AS cnt FROM post_ratings WHERE post_id = ?", postId);
        Map<String, Object> postRow =
                jdbcTemplate.queryForMap("SELECT rating_sum, rating_count FROM posts WHERE id = ?", postId);
        assertThat(((Number) detail.get("cnt")).longValue()).isEqualTo(RATER_THREADS);
        assertThat(((Number) postRow.get("rating_count")).longValue())
                .isEqualTo(((Number) detail.get("cnt")).longValue());
        assertThat(((Number) postRow.get("rating_sum")).longValue())
                .isEqualTo(((Number) detail.get("sum_score")).longValue());
        assertThat(jdbcTemplate.queryForObject(
                        "SELECT score FROM post_ratings WHERE post_id = ? AND user_id = ?",
                        Integer.class,
                        postId,
                        raters.get(0)))
                .isEqualTo(5);
    }

    @Test
    void concurrentDuplicateCommentDeleteNeverDoubleDecrementsCount() throws Exception {
        UUID author = registerUser("cdel_author_");
        UUID commenter = registerUser("cdel_commenter_");
        UUID postId = insertPost(author);
        String token = login(accountOf(commenter));

        UUID doomedRoot = createComment(token, postId, "即将被并发删除的根评论");
        createComment(token, postId, "保持不动的另一条根评论");
        assertThat(count("SELECT comment_count FROM posts WHERE id = ?", postId))
                .isEqualTo(2);

        // 两线程同时删除同一评论：一人成功一人 404，公开计数只减一次
        List<MvcResult> results = runConcurrently(2, ignored -> {
            try {
                return mockMvc.perform(delete("/api/v1/comments/{commentId}", doomedRoot)
                                .header(HttpHeaders.AUTHORIZATION, bearer(token)))
                        .andReturn();
            } catch (Exception ex) {
                throw new RuntimeException(ex);
            }
        });
        int successes = 0;
        int notFounds = 0;
        for (MvcResult result : results) {
            int status = result.getResponse().getStatus();
            if (status == 200) {
                successes++;
            } else if (status == 404) {
                notFounds++;
            } else {
                throw new AssertionError("并发删除出现非预期状态码: " + status);
            }
        }
        assertThat(successes + notFounds).isEqualTo(2);
        assertThat(count("SELECT comment_count FROM posts WHERE id = ?", postId))
                .as("并发重复删除不得双扣 comment_count")
                .isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM comments WHERE id = ?", String.class, doomedRoot))
                .isEqualTo("DELETED");
    }

    @Test
    void concurrentInteractionsAcrossPostsInReverseOrderStayConsistent() throws Exception {
        UUID author = registerUser("multi_author_");
        List<UUID> postIds = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            postIds.add(insertPost(author));
        }
        // 乱序 UUID 逐线程并发互动（点赞+收藏+评分三连），断言全部成功且计数精确
        List<UUID> interactors = new ArrayList<>();
        List<String> tokens = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            UUID interactor = registerUser("multi_user_" + i + "_");
            interactors.add(interactor);
            tokens.add(login(accountOf(interactor)));
        }

        runConcurrently(tokens.size(), index -> {
            try {
                UUID postId = postIds.get(index % postIds.size());
                mockMvc.perform(post("/api/v1/posts/{postId}/likes", postId)
                                .header(HttpHeaders.AUTHORIZATION, bearer(tokens.get(index))))
                        .andExpect(status().isOk());
                mockMvc.perform(post("/api/v1/posts/{postId}/collects", postId)
                                .header(HttpHeaders.AUTHORIZATION, bearer(tokens.get(index))))
                        .andExpect(status().isOk());
                return mockMvc.perform(put("/api/v1/posts/{postId}/rating", postId)
                                .header(HttpHeaders.AUTHORIZATION, bearer(tokens.get(index)))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(Map.of("score", 4))))
                        .andExpect(status().isOk())
                        .andReturn();
            } catch (Exception ex) {
                throw new RuntimeException(ex);
            }
        });

        int expectedPerPost = tokens.size() / postIds.size();
        for (UUID postId : postIds) {
            Map<String, Object> row = jdbcTemplate.queryForMap(
                    "SELECT like_count, collect_count, rating_count FROM posts WHERE id = ?", postId);
            long expected = expectedPerPost + (postIds.indexOf(postId) < tokens.size() % postIds.size() ? 1 : 0);
            assertThat(((Number) row.get("like_count")).longValue())
                    .as("post %s like_count", postId)
                    .isEqualTo(expected);
            assertThat(((Number) row.get("collect_count")).longValue())
                    .as("post %s collect_count", postId)
                    .isEqualTo(expected);
            assertThat(((Number) row.get("rating_count")).longValue())
                    .as("post %s rating_count", postId)
                    .isEqualTo(expected);
        }
    }

    /** CountDownLatch 同时放行 + 带超时 Future.get，严禁 Thread.sleep 盲等。 */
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

    private UUID insertPost(UUID authorId) {
        UUID postId = UuidV7Generator.generate();
        jdbcTemplate.update(
                """
                INSERT INTO posts (id, author_id, title, content, post_type, visibility, status, audit_status)
                VALUES (?::uuid, ?::uuid, ?, ?, 'TEXT', 'PUBLIC', 'PUBLISHED', 'AI_PASSED')
                """,
                postId.toString(),
                authorId.toString(),
                "并发回归作品",
                "正文");
        createdPostIds.add(postId);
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
