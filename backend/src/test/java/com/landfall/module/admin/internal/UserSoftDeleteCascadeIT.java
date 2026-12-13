package com.landfall.module.admin.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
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
 * 真实 {@code DELETE /api/v1/admin/users/{userId}} 软删级联回归：同一事务内清空双向关注、
 * 软删作品并解绑媒体、软删评论并精确回退他人作品的赞/藏/评分/评论计数；
 * 软删与该用户在途写请求、多作品反序并发互动并发执行时零孤儿脏记录、零死锁（无 40P01）。
 */
@AutoConfigureMockMvc
class UserSoftDeleteCascadeIT extends AbstractIntegrationTest {

    private static final int AWAIT_SECONDS = 30;

    private final MockMvc mockMvc;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbcTemplate;
    private final List<UUID> createdUserIds = new ArrayList<>();
    private final List<UUID> createdPostIds = new ArrayList<>();

    @Autowired
    UserSoftDeleteCascadeIT(MockMvc mockMvc, ObjectMapper objectMapper, JdbcTemplate jdbcTemplate) {
        this.mockMvc = mockMvc;
        this.objectMapper = objectMapper;
        this.jdbcTemplate = jdbcTemplate;
    }

    @AfterEach
    void cleanupCreatedData() {
        for (UUID userId : createdUserIds) {
            jdbcTemplate.update("DELETE FROM comments WHERE user_id = ?", userId);
            jdbcTemplate.update("DELETE FROM post_likes WHERE user_id = ?", userId);
            jdbcTemplate.update("DELETE FROM post_collects WHERE user_id = ?", userId);
            jdbcTemplate.update("DELETE FROM post_ratings WHERE user_id = ?", userId);
            jdbcTemplate.update("DELETE FROM media_assets WHERE uploader_id = ?", userId);
        }
        for (UUID postId : createdPostIds) {
            jdbcTemplate.update("DELETE FROM comments WHERE post_id = ?", postId);
            jdbcTemplate.update("DELETE FROM post_tags WHERE post_id = ?", postId);
            jdbcTemplate.update("DELETE FROM post_likes WHERE post_id = ?", postId);
            jdbcTemplate.update("DELETE FROM post_collects WHERE post_id = ?", postId);
            jdbcTemplate.update("DELETE FROM post_ratings WHERE post_id = ?", postId);
            jdbcTemplate.update("DELETE FROM posts WHERE id = ?", postId);
        }
        for (UUID userId : createdUserIds) {
            jdbcTemplate.update("DELETE FROM user_follows WHERE follower_id = ? OR followee_id = ?", userId, userId);
            jdbcTemplate.update("DELETE FROM sys_user_role WHERE user_id = ?", userId);
            jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", userId);
        }
        createdPostIds.clear();
        createdUserIds.clear();
    }

    @Test
    void softDeleteUserCascadesFollowsPostsCommentsAndInteractionCountersExactly() throws Exception {
        String adminToken = login("admin", "Admin123456");

        UUID author = registerUser("sd_author_"); // 他人：作品与评论的持有者
        UUID victim = registerUser("sd_victim_"); // 被软删用户
        UUID bystander = registerUser("sd_bystander_"); // 只被关注
        String authorToken = login(accountOf(author));
        String victimToken = login(accountOf(victim));

        // 受害者自己的作品（带一个已绑定媒体素材）与双向关注
        UUID victimPost = insertPost(victim, "PUBLIC");
        UUID boundAsset = insertBoundAsset(victim, victimPost);
        follow(author, victim);
        follow(victim, author);
        follow(victim, bystander);

        // 受害者在他人作品上的完整互动足迹：赞、藏、评分、根评论 + 他人的子回复挂其楼层
        UUID authorPost = insertPost(author, "PUBLIC");
        like(victimToken, authorPost);
        collect(victimToken, authorPost);
        rate(victimToken, authorPost, 5);
        UUID victimRoot = createComment(victimToken, authorPost, "受害者在他作品的根评论");
        createComment(authorToken, authorPost, victimRoot, "作者挂在受害者楼下的回复");
        createComment(authorToken, authorPost, "作者自己的根评论");

        Map<String, Object> before = jdbcTemplate.queryForMap(
                "SELECT like_count, collect_count, comment_count, rating_count, rating_sum FROM posts WHERE id = ?",
                authorPost);
        assertThat(((Number) before.get("like_count")).longValue()).isEqualTo(1);
        assertThat(((Number) before.get("collect_count")).longValue()).isEqualTo(1);
        assertThat(((Number) before.get("comment_count")).longValue()).isEqualTo(3);
        assertThat(((Number) before.get("rating_count")).longValue()).isEqualTo(1);
        assertThat(((Number) before.get("rating_sum")).longValue()).isEqualTo(5);

        // 真实软删入口触发同事务级联
        mockMvc.perform(delete("/api/v1/admin/users/{userId}", victim)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken)))
                .andExpect(status().isOk());

        // 关注关系清空；关注过他的他人主页粉丝/关注列表照常 200，无孤儿指针炸 500
        assertThat(count("SELECT COUNT(*) FROM user_follows WHERE follower_id = ? OR followee_id = ?", victim, victim))
                .isZero();
        mockMvc.perform(get("/api/v1/public/users/{userId}/followers", author)).andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/public/users/{userId}/following", author)).andExpect(status().isOk());

        // 受害者作品软删 + 媒体解绑（供孤儿清理任务回收 S3 对象）
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM posts WHERE id = ?", String.class, victimPost))
                .isEqualTo("DELETED");
        assertThat(jdbcTemplate.queryForObject(
                        "SELECT post_id::text FROM media_assets WHERE id = ?", String.class, boundAsset))
                .isNull();

        // 受害者评论转 DELETED 终态；他人作品的赞/藏/评分/评论计数精确回退
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM comments WHERE id = ?", String.class, victimRoot))
                .isEqualTo("DELETED");
        Map<String, Object> after = jdbcTemplate.queryForMap(
                "SELECT like_count, collect_count, comment_count, rating_count, rating_sum FROM posts WHERE id = ?",
                authorPost);
        assertThat(((Number) after.get("like_count")).longValue()).isZero();
        assertThat(((Number) after.get("collect_count")).longValue()).isZero();
        // 作者根评论仍在；作者挂在受害者楼下的回复因根转 DELETED 自动退出公开计数
        assertThat(((Number) after.get("comment_count")).longValue()).isEqualTo(1);
        assertThat(((Number) after.get("rating_count")).longValue()).isZero();
        assertThat(((Number) after.get("rating_sum")).longValue()).isZero();

        // 互动明细零残留
        assertThat(count("SELECT COUNT(*) FROM post_likes WHERE user_id = ?", victim))
                .isZero();
        assertThat(count("SELECT COUNT(*) FROM post_collects WHERE user_id = ?", victim))
                .isZero();
        assertThat(count("SELECT COUNT(*) FROM post_ratings WHERE user_id = ?", victim))
                .isZero();
        assertThat(count("SELECT COUNT(*) FROM comments WHERE user_id = ? AND status <> 'DELETED'", victim))
                .isZero();
        // 受害者没有存活作品残留
        assertThat(count("SELECT COUNT(*) FROM posts WHERE author_id = ? AND status <> 'DELETED'", victim))
                .isZero();
    }

    @Test
    void softDeleteRacingInFlightWritesLeavesNoOrphanRowsOrDeadlocks() throws Exception {
        String adminToken = login("admin", "Admin123456");

        UUID author = registerUser("race_author_");
        UUID victim = registerUser("race_victim_");
        String victimToken = login(accountOf(victim));

        // 三个乱序作品：受害者并发反序互动（点赞 + 收藏 + 评分）
        List<UUID> postIds = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            postIds.add(insertPost(author, "PUBLIC"));
        }

        ExecutorService executor = Executors.newFixedThreadPool(5);
        try {
            CountDownLatch ready = new CountDownLatch(5);
            CountDownLatch start = new CountDownLatch(1);
            List<Future<String>> outcomes = new ArrayList<>(5);
            // 受害者的三个在途互动（乱序作品）+ 在途关注/发帖 + 后台软删并发放行
            for (int i = 2; i >= 0; i--) {
                UUID postId = postIds.get(i);
                outcomes.add(executor.submit(() -> {
                    ready.countDown();
                    start.await();
                    try {
                        mockMvc.perform(post("/api/v1/posts/{postId}/likes", postId)
                                        .header(HttpHeaders.AUTHORIZATION, bearer(victimToken)))
                                .andReturn();
                        mockMvc.perform(post("/api/v1/posts/{postId}/collects", postId)
                                        .header(HttpHeaders.AUTHORIZATION, bearer(victimToken)))
                                .andReturn();
                        return mockMvc.perform(put("/api/v1/posts/{postId}/rating", postId)
                                        .header(HttpHeaders.AUTHORIZATION, bearer(victimToken))
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(objectMapper.writeValueAsString(Map.of("score", 4))))
                                .andReturn()
                                .getResponse()
                                .getContentAsString();
                    } catch (Exception ex) {
                        throw new RuntimeException(ex);
                    }
                }));
            }
            outcomes.add(executor.submit(() -> {
                ready.countDown();
                start.await();
                try {
                    mockMvc.perform(post("/api/v1/users/{userId}/follow", author)
                                    .header(HttpHeaders.AUTHORIZATION, bearer(victimToken)))
                            .andReturn();
                    return mockMvc.perform(post("/api/v1/posts")
                                    .header(HttpHeaders.AUTHORIZATION, bearer(victimToken))
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(objectMapper.writeValueAsString(Map.of(
                                            "title", "在途并发新帖",
                                            "content", "测试软删并发回写",
                                            "visibility", "PUBLIC",
                                            "tagNames", List.of(),
                                            "assetIds", List.of()))))
                            .andReturn()
                            .getResponse()
                            .getContentAsString();
                } catch (Exception ex) {
                    throw new RuntimeException(ex);
                }
            }));
            outcomes.add(executor.submit(() -> {
                ready.countDown();
                start.await();
                try {
                    return mockMvc.perform(delete("/api/v1/admin/users/{userId}", victim)
                                    .header(HttpHeaders.AUTHORIZATION, bearer(adminToken)))
                            .andReturn()
                            .getResponse()
                            .getContentAsString();
                } catch (Exception ex) {
                    throw new RuntimeException(ex);
                }
            }));

            assertThat(ready.await(AWAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            for (Future<String> outcome : outcomes) {
                String body = outcome.get(AWAIT_SECONDS, TimeUnit.SECONDS);
                assertThat(body).as("并发软删不得出现死锁或系统错误").doesNotContain("10500").doesNotContain("40P01");
            }
        } finally {
            executor.shutdownNow();
        }

        // 无论互动与软删的交错顺序如何，最终状态零孤儿：要么互动被级联清理，要么从未写入
        assertThat(count("SELECT COUNT(*) FROM post_likes WHERE user_id = ?", victim))
                .isZero();
        assertThat(count("SELECT COUNT(*) FROM post_collects WHERE user_id = ?", victim))
                .isZero();
        assertThat(count("SELECT COUNT(*) FROM post_ratings WHERE user_id = ?", victim))
                .isZero();
        assertThat(count("SELECT COUNT(*) FROM user_follows WHERE follower_id = ? OR followee_id = ?", victim, victim))
                .isZero();
        assertThat(count("SELECT COUNT(*) FROM posts WHERE author_id = ? AND status <> 'DELETED'", victim))
                .isZero();
        for (UUID postId : postIds) {
            Map<String, Object> row = jdbcTemplate.queryForMap(
                    "SELECT like_count, collect_count, rating_count, comment_count FROM posts WHERE id = ?", postId);
            assertThat(((Number) row.get("like_count")).longValue())
                    .as("post %s like_count", postId)
                    .isZero();
            assertThat(((Number) row.get("collect_count")).longValue())
                    .as("post %s collect_count", postId)
                    .isZero();
            assertThat(((Number) row.get("rating_count")).longValue())
                    .as("post %s rating_count", postId)
                    .isZero();
        }
    }

    private void follow(UUID followerId, UUID followeeId) {
        jdbcTemplate.update(
                "INSERT INTO user_follows (id, follower_id, followee_id) VALUES (?::uuid, ?::uuid, ?::uuid) ON CONFLICT DO NOTHING",
                UuidV7Generator.generate().toString(),
                followerId.toString(),
                followeeId.toString());
    }

    private UUID insertPost(UUID authorId, String visibility) {
        UUID postId = UuidV7Generator.generate();
        jdbcTemplate.update(
                """
                INSERT INTO posts (id, author_id, title, content, post_type, visibility, status, audit_status)
                VALUES (?::uuid, ?::uuid, ?, ?, 'TEXT', ?, 'PUBLISHED', 'AI_PASSED')
                """,
                postId.toString(),
                authorId.toString(),
                "软删级联回归作品",
                "正文",
                visibility);
        createdPostIds.add(postId);
        return postId;
    }

    private UUID insertBoundAsset(UUID uploaderId, UUID postId) {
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
        return assetId;
    }

    private void like(String token, UUID postId) throws Exception {
        mockMvc.perform(post("/api/v1/posts/{postId}/likes", postId).header(HttpHeaders.AUTHORIZATION, bearer(token)))
                .andExpect(status().isOk());
    }

    private void collect(String token, UUID postId) throws Exception {
        mockMvc.perform(post("/api/v1/posts/{postId}/collects", postId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(token)))
                .andExpect(status().isOk());
    }

    private void rate(String token, UUID postId, int score) throws Exception {
        mockMvc.perform(put("/api/v1/posts/{postId}/rating", postId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("score", score))))
                .andExpect(status().isOk());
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

    private UUID createComment(String token, UUID postId, UUID parentId, String content) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/posts/{postId}/comments", postId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                Map.of("parentId", parentId.toString(), "content", content))))
                .andExpect(status().isOk())
                .andReturn();
        return UUID.fromString(objectMapper
                .readTree(result.getResponse().getContentAsString())
                .at("/data/commentId")
                .asText());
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

    private String login(String account, String password) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("account", account, "password", password))))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper
                .readTree(result.getResponse().getContentAsString())
                .at("/data/token")
                .asText();
    }

    private String login(String account) throws Exception {
        return login(account, "Pass123456");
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
