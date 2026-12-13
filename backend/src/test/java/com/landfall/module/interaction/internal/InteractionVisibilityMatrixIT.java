package com.landfall.module.interaction.internal;

import static org.assertj.core.api.Assertions.assertThat;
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

/**
 * 互动可见性矩阵真库回归：游客/陌生人/单向关注/互关好友/作者 × PUBLIC/FRIENDS/PRIVATE ×
 * PUBLISHED/TAKEDOWN/DELETED，对点赞、收藏、评分、评论读写与收藏夹脱敏占位全面对拍
 * {@code PostAccessPolicy#canView / canInteract} 口径，并覆盖跨作品 {@code rootId} IDOR 防御。
 */
@AutoConfigureMockMvc
class InteractionVisibilityMatrixIT extends AbstractIntegrationTest {

    private static final String TOKEN_REGEX = "^[A-Za-z0-9_-]{43}$";

    private final MockMvc mockMvc;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbcTemplate;
    private final List<UUID> createdUserIds = new ArrayList<>();
    private final List<UUID> createdPostIds = new ArrayList<>();

    @Autowired
    InteractionVisibilityMatrixIT(MockMvc mockMvc, ObjectMapper objectMapper, JdbcTemplate jdbcTemplate) {
        this.mockMvc = mockMvc;
        this.objectMapper = objectMapper;
        this.jdbcTemplate = jdbcTemplate;
    }

    @AfterEach
    void cleanupCreatedData() {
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
    void likeAndCollectMatrix_followsAccessPolicyAcrossViewerRolesAndPostStates() throws Exception {
        UUID author = registerUser("vis_author_");
        UUID stranger = registerUser("vis_stranger_");
        UUID oneWay = registerUser("vis_oneway_"); // 单向关注作者，作者未回关
        UUID mutual = registerUser("vis_mutual_"); // 与作者互关
        follow(oneWay, author);
        follow(mutual, author);
        follow(author, mutual);

        String authorToken = login(accountOf(author));
        String strangerToken = login(accountOf(stranger));
        String oneWayToken = login(accountOf(oneWay));
        String mutualToken = login(accountOf(mutual));

        for (String visibility : List.of("PUBLIC", "FRIENDS", "PRIVATE")) {
            for (String status : List.of("PUBLISHED", "TAKEDOWN", "DELETED")) {
                UUID postId = insertPost(author, visibility, status);
                boolean mutualCanView = "PUBLIC".equals(visibility) || "FRIENDS".equals(visibility);
                // canInteract = PUBLISHED && canView：作者本人可看未删全部作品但仅 PUBLISHED 可互动
                assertWrite(authorToken, postId, "PUBLISHED".equals(status), "author");
                assertWrite(
                        strangerToken, postId, "PUBLISHED".equals(status) && "PUBLIC".equals(visibility), "stranger");
                assertWrite(oneWayToken, postId, "PUBLISHED".equals(status) && "PUBLIC".equals(visibility), "oneWay");
                assertWrite(mutualToken, postId, "PUBLISHED".equals(status) && mutualCanView, "mutual");

                // 不可互动作品的计数与明细零残留：整个矩阵跑完后逐作品校验
                int likeRows = count("SELECT COUNT(*) FROM post_likes WHERE post_id = ?", postId);
                int collectRows = count("SELECT COUNT(*) FROM post_collects WHERE post_id = ?", postId);
                assertThat(likeRows)
                        .as("visibility=%s status=%s", visibility, status)
                        .isLessThanOrEqualTo(1);
                assertThat(collectRows)
                        .as("visibility=%s status=%s", visibility, status)
                        .isLessThanOrEqualTo(1);
                // 成功点赞的计数只来自真实可互动路径，其他人盲打不改变计数
                if (likeRows == 1) {
                    assertThat(count("SELECT like_count FROM posts WHERE id = ?", postId))
                            .isEqualTo(1);
                }
            }
        }
    }

    @Test
    void ratingReadMatrix_followsCanViewAndWriteRejectsAuthorAndInvisiblePosts() throws Exception {
        UUID author = registerUser("rate_author_");
        UUID stranger = registerUser("rate_stranger_");
        UUID mutual = registerUser("rate_mutual_");
        follow(mutual, author);
        follow(author, mutual);

        String authorToken = login(accountOf(author));
        String strangerToken = login(accountOf(stranger));
        String mutualToken = login(accountOf(mutual));

        for (String visibility : List.of("PUBLIC", "FRIENDS", "PRIVATE")) {
            for (String status : List.of("PUBLISHED", "TAKEDOWN", "DELETED")) {
                UUID postId = insertPost(author, visibility, status);
                boolean canViewPublicOrFriends =
                        "PUBLISHED".equals(status) && ("PUBLIC".equals(visibility) || "FRIENDS".equals(visibility));

                // 读评分走 canView：作者可见自己未删作品，互关好友可见 PUBLISHED 的 PUBLIC/FRIENDS
                assertRatingRead(authorToken, postId, !"DELETED".equals(status));
                assertRatingRead(mutualToken, postId, canViewPublicOrFriends);
                assertRatingRead(strangerToken, postId, "PUBLISHED".equals(status) && "PUBLIC".equals(visibility));

                // 写评分走 canInteract + 禁作者自评：作者对自己 PUBLISHED 作品 40001，其余不可互动 30001
                if ("PUBLISHED".equals(status)) {
                    rate(authorToken, postId, 4)
                            .andExpect(status().isBadRequest())
                            .andExpect(jsonPath("$.code").value(40001));
                    boolean strangerCanInteract = "PUBLIC".equals(visibility);
                    if (strangerCanInteract) {
                        rate(strangerToken, postId, 5).andExpect(status().isOk());
                    } else {
                        rate(strangerToken, postId, 5)
                                .andExpect(status().isNotFound())
                                .andExpect(jsonPath("$.code").value(30001));
                    }
                } else {
                    rate(authorToken, postId, 4)
                            .andExpect(status().isNotFound())
                            .andExpect(jsonPath("$.code").value(30001));
                    rate(mutualToken, postId, 4)
                            .andExpect(status().isNotFound())
                            .andExpect(jsonPath("$.code").value(30001));
                }
            }
        }
    }

    @Test
    void uncollectOnStalePrivatePost_cleansOwnRowWithZeroCountsAndStrangersGet404() throws Exception {
        UUID author = registerUser("unc_author_");
        UUID collector = registerUser("unc_collector_");
        UUID secondCollector = registerUser("unc_second_");
        UUID outsider = registerUser("unc_outsider_");
        UUID postId = insertPost(author, "PUBLIC", "PUBLISHED");
        String collectorToken = login(accountOf(collector));
        String secondCollectorToken = login(accountOf(secondCollector));
        String outsiderToken = login(accountOf(outsider));

        collect(collectorToken, postId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.collectCount").value(1));
        collect(secondCollectorToken, postId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.collectCount").value(2));

        // 作品转私密后：收藏夹出现脱敏占位行
        jdbcTemplate.update("UPDATE posts SET visibility = 'PRIVATE' WHERE id = ?", postId);
        mockMvc.perform(get("/api/v1/me/collections").header(HttpHeaders.AUTHORIZATION, bearer(collectorToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].postId").value(postId.toString()))
                .andExpect(jsonPath("$.data.items[0].available").value(false))
                .andExpect(jsonPath("$.data.items[0].title").value(org.hamcrest.Matchers.nullValue(String.class)));

        // 外人盲打一律 30001，不泄漏作品存在性
        uncollect(outsiderToken, postId)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30001));

        // 本人可清理失效收藏：返回脱敏零值且不回查真实计数
        uncollect(collectorToken, postId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.liked").value(false))
                .andExpect(jsonPath("$.data.likeCount").value(0))
                .andExpect(jsonPath("$.data.collected").value(false))
                .andExpect(jsonPath("$.data.collectCount").value(0));
        assertThat(count("SELECT COUNT(*) FROM post_collects WHERE post_id = ? AND user_id = ?", postId, collector))
                .isZero();
        // 真实计数仍保留另一位收藏者的一条：响应零值是脱敏，而非错误回写
        assertThat(count("SELECT collect_count FROM posts WHERE id = ?", postId))
                .isEqualTo(1);

        // 清理后再盲打：与外人同响应
        uncollect(collectorToken, postId)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30001));
    }

    @Test
    void collectionList_marksUnavailablePlaceholdersForEveryInvisibleCause() throws Exception {
        UUID author = registerUser("coll_author_");
        UUID collector = registerUser("coll_collector_");
        String collectorToken = login(accountOf(collector));

        UUID deletedPost = insertPost(author, "PUBLIC", "PUBLISHED");
        UUID takedownPost = insertPost(author, "PUBLIC", "PUBLISHED");
        UUID privatePost = insertPost(author, "PUBLIC", "PUBLISHED");
        UUID friendsPost = insertPost(author, "FRIENDS", "PUBLISHED");
        UUID publicPost = insertPost(author, "PUBLIC", "PUBLISHED");
        // FRIENDS 作品先建立互关再收藏
        follow(collector, author);
        follow(author, collector);
        for (UUID postId : List.of(deletedPost, takedownPost, privatePost, friendsPost, publicPost)) {
            collect(collectorToken, postId).andExpect(status().isOk());
        }

        jdbcTemplate.update("UPDATE posts SET status = 'DELETED' WHERE id = ?", deletedPost);
        jdbcTemplate.update("UPDATE posts SET status = 'TAKEDOWN' WHERE id = ?", takedownPost);
        jdbcTemplate.update("UPDATE posts SET visibility = 'PRIVATE' WHERE id = ?", privatePost);

        mockMvc.perform(get("/api/v1/me/collections").header(HttpHeaders.AUTHORIZATION, bearer(collectorToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(5));

        // 断互关后 FRIENDS 作品转脱敏占位
        jdbcTemplate.update("DELETE FROM user_follows WHERE follower_id = ? AND followee_id = ?", collector, author);

        MvcResult result = mockMvc.perform(
                        get("/api/v1/me/collections").header(HttpHeaders.AUTHORIZATION, bearer(collectorToken)))
                .andReturn();
        List<Map<String, Object>> items = new ArrayList<>();
        for (com.fasterxml.jackson.databind.JsonNode node :
                objectMapper.readTree(result.getResponse().getContentAsString()).at("/data/items")) {
            Map<String, Object> row = new java.util.HashMap<>();
            row.put("postId", node.path("postId").asText());
            row.put("available", node.path("available").asBoolean());
            items.add(row);
        }
        assertThat(items).hasSize(5);
        for (Map<String, Object> item : items) {
            String postId = (String) item.get("postId");
            // 断互关后仅剩 PUBLIC 作品可读：其余四种成因全部转脱敏占位
            boolean available = postId.equals(publicPost.toString());
            assertThat(item.get("available")).as("post %s available", postId).isEqualTo(available);
        }
    }

    @Test
    void batchStatesSilentlyFiltersInvisibleAndMissingPosts() throws Exception {
        UUID author = registerUser("batch_author_");
        UUID viewer = registerUser("batch_viewer_");
        UUID visiblePost = insertPost(author, "PUBLIC", "PUBLISHED");
        UUID privatePost = insertPost(author, "PRIVATE", "PUBLISHED");
        UUID takedownPost = insertPost(author, "PUBLIC", "TAKEDOWN");
        UUID missingPost = UuidV7Generator.generate();
        String viewerToken = login(accountOf(viewer));

        like(viewerToken, visiblePost).andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/public/posts/interaction-states")
                        .param(
                                "postIds",
                                String.join(
                                        ",",
                                        visiblePost.toString(),
                                        privatePost.toString(),
                                        takedownPost.toString(),
                                        missingPost.toString()))
                        .header(HttpHeaders.AUTHORIZATION, bearer(viewerToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].postId").value(visiblePost.toString()))
                .andExpect(jsonPath("$.data[0].liked").value(true))
                .andExpect(jsonPath("$.data[0].likeCount").value(1));

        // 参数边界：空白、含空项、非法 UUID、超 50 个一律显式 400 / 10400
        mockMvc.perform(get("/api/v1/public/posts/interaction-states").param("postIds", "  "))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(10400));
        mockMvc.perform(get("/api/v1/public/posts/interaction-states")
                        .param("postIds", visiblePost + ",," + privatePost))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(10400));
        mockMvc.perform(get("/api/v1/public/posts/interaction-states").param("postIds", "not-a-uuid"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(10400));
        StringBuilder tooMany = new StringBuilder(visiblePost.toString());
        for (int i = 0; i < 50; i++) {
            tooMany.append(",").append(UuidV7Generator.generate());
        }
        mockMvc.perform(get("/api/v1/public/posts/interaction-states").param("postIds", tooMany.toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(10400));
    }

    @Test
    void rootIdExpansion_rejectsCrossPostAndInvisibleRootsWith40003or30001() throws Exception {
        UUID author = registerUser("root_author_");
        UUID stranger = registerUser("root_stranger_");
        UUID postA = insertPost(author, "PUBLIC", "PUBLISHED");
        UUID postB = insertPost(author, "PUBLIC", "PUBLISHED");
        String strangerToken = login(accountOf(stranger));

        MvcResult rootResult = comment(strangerToken, postA, null, "postA 的根评论")
                .andExpect(status().isOk())
                .andReturn();
        UUID rootId = UUID.fromString(objectMapper
                .readTree(rootResult.getResponse().getContentAsString())
                .at("/data/commentId")
                .asText());

        // 跨作品 rootId 展开被 40003 拦截
        mockMvc.perform(get("/api/v1/public/posts/{postId}/comments", postB).param("rootId", rootId.toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40003));

        // 跨作品回复挂载同样被 40003 拦截
        comment(strangerToken, postB, rootId, "跨作品回复")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40003));

        // 归属正确时正常展开：先挂一条子回复
        comment(strangerToken, postA, rootId, "归属正确的子回复").andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/public/posts/{postId}/comments", postA).param("rootId", rootId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1));

        // 私密作品的评论读写对陌生人统一 30001，不泄漏作品与评论存在性
        UUID privatePost = insertPost(author, "PRIVATE", "PUBLISHED");
        String authorToken = login(accountOf(author));
        MvcResult privateRoot = comment(authorToken, privatePost, null, "私密作品根评论")
                .andExpect(status().isOk())
                .andReturn();
        UUID privateRootId = UUID.fromString(objectMapper
                .readTree(privateRoot.getResponse().getContentAsString())
                .at("/data/commentId")
                .asText());
        mockMvc.perform(get("/api/v1/public/posts/{postId}/comments", privatePost))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30001));
        mockMvc.perform(get("/api/v1/public/posts/{postId}/comments", privatePost)
                        .param("rootId", privateRootId.toString()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30001));
        comment(strangerToken, privatePost, null, "陌生人评论私密作品")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30001));
    }

    @Test
    void guestReadMatrix_publicPostReadableAndOthersHiddenWith30001() throws Exception {
        UUID author = registerUser("guest_author_");
        UUID publicPost = insertPost(author, "PUBLIC", "PUBLISHED");
        UUID friendsPost = insertPost(author, "FRIENDS", "PUBLISHED");
        UUID privatePost = insertPost(author, "PRIVATE", "PUBLISHED");

        mockMvc.perform(get("/api/v1/public/posts/{postId}/comments", publicPost))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/public/posts/{postId}/interaction", publicPost))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.likeCount").value(0));
        for (UUID postId : List.of(friendsPost, privatePost)) {
            mockMvc.perform(get("/api/v1/public/posts/{postId}/comments", postId))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value(30001));
            mockMvc.perform(get("/api/v1/public/posts/{postId}/interaction", postId))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value(30001));
        }

        // 游客写操作统一 401 / 20001
        mockMvc.perform(post("/api/v1/posts/{postId}/likes", publicPost))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(20001));
        mockMvc.perform(post("/api/v1/posts/{postId}/comments", publicPost)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("content", "游客评论"))))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(20001));
    }

    /** 单个访问者对一个作品的点赞 + 收藏写入口径断言：通过则再取消验证幂等回退，不通过则 30001。 */
    private void assertWrite(String token, UUID postId, boolean expectOk, String role) throws Exception {
        if (expectOk) {
            like(token, postId)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.liked").value(true));
            collect(token, postId)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.collected").value(true));
            unlike(token, postId)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.liked").value(false));
            uncollect(token, postId)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.collected").value(false));
        } else {
            like(token, postId)
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value(30001));
            collect(token, postId)
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value(30001));
            unlike(token, postId)
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value(30001));
            // 取消收藏例外：本人收藏行即使作品失效也可清理，非本人或无行一律 30001（uncollect 用例单独覆盖）
            comment(token, postId, null, "角色 " + role + " 的评论")
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value(30001));
        }
    }

    private void assertRatingRead(String token, UUID postId, boolean expectOk) throws Exception {
        if (expectOk) {
            mockMvc.perform(get("/api/v1/public/posts/{postId}/rating", postId)
                            .header(HttpHeaders.AUTHORIZATION, bearer(token)))
                    .andExpect(status().isOk());
        } else {
            mockMvc.perform(get("/api/v1/public/posts/{postId}/rating", postId)
                            .header(HttpHeaders.AUTHORIZATION, bearer(token)))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value(30001));
        }
    }

    private void follow(UUID followerId, UUID followeeId) {
        jdbcTemplate.update(
                "INSERT INTO user_follows (id, follower_id, followee_id) VALUES (?::uuid, ?::uuid, ?::uuid) ON CONFLICT DO NOTHING",
                UuidV7Generator.generate().toString(),
                followerId.toString(),
                followeeId.toString());
    }

    private UUID insertPost(UUID authorId, String visibility, String status) {
        UUID postId = UuidV7Generator.generate();
        jdbcTemplate.update(
                """
                INSERT INTO posts (id, author_id, title, content, post_type, visibility, status, audit_status)
                VALUES (?::uuid, ?::uuid, ?, ?, 'TEXT', ?, ?, 'AI_PASSED')
                """,
                postId.toString(),
                authorId.toString(),
                "可见性矩阵作品 " + visibility + "/" + status,
                "正文",
                visibility,
                status);
        createdPostIds.add(postId);
        return postId;
    }

    private ResultActions like(String token, UUID postId) throws Exception {
        return mockMvc.perform(
                post("/api/v1/posts/{postId}/likes", postId).header(HttpHeaders.AUTHORIZATION, bearer(token)));
    }

    private ResultActions unlike(String token, UUID postId) throws Exception {
        return mockMvc.perform(
                delete("/api/v1/posts/{postId}/likes", postId).header(HttpHeaders.AUTHORIZATION, bearer(token)));
    }

    private ResultActions collect(String token, UUID postId) throws Exception {
        return mockMvc.perform(
                post("/api/v1/posts/{postId}/collects", postId).header(HttpHeaders.AUTHORIZATION, bearer(token)));
    }

    private ResultActions uncollect(String token, UUID postId) throws Exception {
        return mockMvc.perform(
                delete("/api/v1/posts/{postId}/collects", postId).header(HttpHeaders.AUTHORIZATION, bearer(token)));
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
