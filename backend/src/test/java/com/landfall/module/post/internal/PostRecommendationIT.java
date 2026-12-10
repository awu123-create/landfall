package com.landfall.module.post.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.landfall.common.id.UuidV7Generator;
import com.landfall.module.post.PostVisibility;
import com.landfall.support.AbstractIntegrationTest;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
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
class PostRecommendationIT extends AbstractIntegrationTest {

    private final MockMvc mockMvc;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbcTemplate;

    private final List<UUID> createdPostIds = new ArrayList<>();
    private final List<UUID> createdTagIds = new ArrayList<>();
    private final List<UUID> createdUserIds = new ArrayList<>();

    @Autowired
    PostRecommendationIT(MockMvc mockMvc, ObjectMapper objectMapper, JdbcTemplate jdbcTemplate) {
        this.mockMvc = mockMvc;
        this.objectMapper = objectMapper;
        this.jdbcTemplate = jdbcTemplate;
    }

    @AfterEach
    void cleanupTestRecords() {
        for (UUID postId : createdPostIds) {
            jdbcTemplate.update("DELETE FROM posts WHERE id = ?", postId);
        }
        createdPostIds.clear();
        for (UUID tagId : createdTagIds) {
            jdbcTemplate.update("DELETE FROM tags WHERE id = ?", tagId);
        }
        createdTagIds.clear();
        for (UUID userId : createdUserIds) {
            jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", userId);
        }
        createdUserIds.clear();
    }

    @Test
    void recommendFeed_ranksByEngagementAndTimeDecayForGuests() throws Exception {
        UUID authorId = registerUser("rec_guest_author_");
        Instant now = Instant.now();

        UUID recentHot = insertPost(
                authorId,
                "近期高互动作品",
                PostVisibility.PUBLIC,
                "PUBLISHED",
                10,
                5,
                3,
                4,
                new BigDecimal("4.80"),
                now.minus(Duration.ofHours(1)));
        UUID recentFresh = insertPost(
                authorId,
                "近期冷启动新作",
                PostVisibility.PUBLIC,
                "PUBLISHED",
                0,
                0,
                0,
                0,
                BigDecimal.ZERO,
                now.minus(Duration.ofHours(1)));
        UUID staleOld = insertPost(
                authorId,
                "二十天前旧作品",
                PostVisibility.PUBLIC,
                "PUBLISHED",
                5,
                2,
                0,
                0,
                BigDecimal.ZERO,
                now.minus(Duration.ofDays(20)));

        List<UUID> ranked = fetchRecommendedIds(null, 1, 20).stream()
                .filter(id -> id.equals(recentHot) || id.equals(recentFresh) || id.equals(staleOld))
                .toList();

        assertEquals(List.of(recentHot, recentFresh, staleOld), ranked);
    }

    @Test
    void recommendFeed_personalizesByUserTagAffinityAndRecordsPostCreateActivity() throws Exception {
        UUID authorId = registerUser("rec_pers_author_");
        UUID viewerId = registerUser("rec_pers_viewer_");
        String viewerToken = login(accountOf(viewerId), "Pass123456");

        String tagSuffix = suffix();
        String photoTagName = "rec_photo_" + tagSuffix;
        String foodTagName = "rec_food_" + tagSuffix;
        UUID photoTagId = insertTag(photoTagName);
        UUID foodTagId = insertTag(foodTagName);

        Instant oneHourAgo = Instant.now().minus(Duration.ofHours(1));
        UUID seedPhotoPost = insertPost(
                authorId,
                "历史摄影交互样本",
                PostVisibility.PUBLIC,
                "PUBLISHED",
                0,
                0,
                0,
                0,
                BigDecimal.ZERO,
                Instant.now().minus(Duration.ofDays(3)));
        UUID targetPhotoPost = insertPost(
                authorId, "海岛星轨摄影新作", PostVisibility.PUBLIC, "PUBLISHED", 1, 0, 0, 0, BigDecimal.ZERO, oneHourAgo);
        UUID popularFoodPost = insertPost(
                authorId, "渔港海鲜探店笔记", PostVisibility.PUBLIC, "PUBLISHED", 3, 0, 0, 0, BigDecimal.ZERO, oneHourAgo);

        bindPostTag(seedPhotoPost, photoTagId);
        bindPostTag(targetPhotoPost, photoTagId);
        bindPostTag(popularFoodPost, foodTagId);

        // 记录登录用户近期对摄影样本的点赞与收藏行为
        insertActivityLog(viewerId, "POST_COLLECT", seedPhotoPost, Instant.now().minus(Duration.ofMinutes(15)));
        insertActivityLog(viewerId, "POST_LIKE", seedPhotoPost, Instant.now().minus(Duration.ofMinutes(10)));

        // 游客视角按纯互动热度：popularFoodPost(3 赞) > targetPhotoPost(1 赞)
        List<UUID> guestOrder = fetchRecommendedIds(null, 1, 20).stream()
                .filter(id -> id.equals(targetPhotoPost) || id.equals(popularFoodPost))
                .toList();
        assertEquals(List.of(popularFoodPost, targetPhotoPost), guestOrder);

        // 登录用户视角叠加摄影标签偏好：targetPhotoPost 排在 popularFoodPost 之前
        List<UUID> personalizedOrder = fetchRecommendedIds(viewerToken, 1, 20).stream()
                .filter(id -> id.equals(targetPhotoPost) || id.equals(popularFoodPost))
                .toList();
        assertEquals(List.of(targetPhotoPost, popularFoodPost), personalizedOrder);

        // 通过真实发帖接口发文时自动写入 POST_CREATE 活跃流水（含 target_id）
        MvcResult createResult = mockMvc.perform(post("/api/v1/posts")
                        .header(HttpHeaders.AUTHORIZATION, bearer(viewerToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "title", "发帖流水验证",
                                "content", "测试发帖同时写入 POST_CREATE 活跃行为流水",
                                "visibility", "PUBLIC",
                                "tagNames", List.of(photoTagName)))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andReturn();
        UUID createdPostId = UUID.fromString(objectMapper
                .readTree(createResult.getResponse().getContentAsString())
                .at("/data/postId")
                .asText());
        createdPostIds.add(createdPostId);

        Integer activityCount = jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*) FROM user_activity_logs
                 WHERE user_id = ? AND action_type = 'POST_CREATE' AND target_id = ?
                """,
                Integer.class,
                viewerId,
                createdPostId);
        assertEquals(1, activityCount);
    }

    @Test
    void recommendFeed_preservesVisibilityIsolationAndPagination() throws Exception {
        UUID authorId = registerUser("rec_vis_author_");
        UUID otherViewerId = registerUser("rec_vis_viewer_");
        String otherViewerToken = login(accountOf(otherViewerId), "Pass123456");
        Instant oneHourAgo = Instant.now().minus(Duration.ofHours(1));

        UUID publicOne = insertPost(
                authorId, "公开推荐一", PostVisibility.PUBLIC, "PUBLISHED", 20, 0, 0, 0, BigDecimal.ZERO, oneHourAgo);
        UUID publicTwo = insertPost(
                authorId, "公开推荐二", PostVisibility.PUBLIC, "PUBLISHED", 10, 0, 0, 0, BigDecimal.ZERO, oneHourAgo);
        UUID publicThree = insertPost(
                authorId, "公开推荐三", PostVisibility.PUBLIC, "PUBLISHED", 2, 0, 0, 0, BigDecimal.ZERO, oneHourAgo);
        UUID privateHuge = insertPost(
                authorId, "私密高赞作品", PostVisibility.PRIVATE, "PUBLISHED", 9999, 0, 0, 0, BigDecimal.ZERO, oneHourAgo);
        UUID friendsHuge = insertPost(
                authorId, "好友高赞作品", PostVisibility.FRIENDS, "PUBLISHED", 8888, 0, 0, 0, BigDecimal.ZERO, oneHourAgo);
        UUID takedownHuge = insertPost(
                authorId, "下架高赞作品", PostVisibility.PUBLIC, "TAKEDOWN", 7777, 0, 0, 0, BigDecimal.ZERO, oneHourAgo);

        List<UUID> guestIds = fetchRecommendedIds(null, 1, 20);
        assertThat(guestIds).contains(publicOne, publicTwo, publicThree);
        assertThat(guestIds).doesNotContain(privateHuge, friendsHuge, takedownHuge);

        List<UUID> otherViewerIds = fetchRecommendedIds(otherViewerToken, 1, 20);
        assertThat(otherViewerIds).contains(publicOne, publicTwo, publicThree);
        assertThat(otherViewerIds).doesNotContain(privateHuge, friendsHuge, takedownHuge);

        // 分页切片验证：第一页 2 条与第二页不重复且保持推荐顺序
        List<UUID> page1 = fetchRecommendedIds(null, 1, 2);
        List<UUID> page2 = fetchRecommendedIds(null, 2, 2);
        assertEquals(2, page1.size());
        assertThat(page1).doesNotContainAnyElementsOf(page2);
    }

    private List<UUID> fetchRecommendedIds(String token, int page, int pageSize) throws Exception {
        var req = get("/api/v1/public/posts")
                .param("sort", "RECOMMEND")
                .param("page", String.valueOf(page))
                .param("pageSize", String.valueOf(pageSize));
        if (token != null) {
            req.header(HttpHeaders.AUTHORIZATION, bearer(token));
        }
        MvcResult result = mockMvc.perform(req)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andReturn();
        JsonNode items =
                objectMapper.readTree(result.getResponse().getContentAsString()).at("/data/items");
        List<UUID> ids = new ArrayList<>();
        for (JsonNode item : items) {
            ids.add(UUID.fromString(item.path("postId").asText()));
        }
        return ids;
    }

    private UUID insertTag(String name) {
        UUID tagId = UuidV7Generator.generate();
        jdbcTemplate.update("INSERT INTO tags (id, name) VALUES (?, ?)", tagId, name);
        createdTagIds.add(tagId);
        return tagId;
    }

    private UUID insertPost(
            UUID authorId,
            String title,
            PostVisibility visibility,
            String status,
            int likeCount,
            int collectCount,
            int commentCount,
            int ratingCount,
            BigDecimal ratingAvg,
            Instant createdAt) {
        UUID postId = UuidV7Generator.generate();
        int ratingSum = ratingCount == 0
                ? 0
                : ratingAvg.multiply(BigDecimal.valueOf(ratingCount)).intValue();
        jdbcTemplate.update(
                """
                INSERT INTO posts (
                    id, author_id, title, content, post_type, visibility, status,
                    like_count, collect_count, comment_count, rating_sum, rating_count, rating_avg,
                    created_at, updated_at
                ) VALUES (?, ?, ?, ?, 'TEXT', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                postId,
                authorId,
                title,
                "推荐排序集成测试正文：" + title,
                visibility.name(),
                status,
                likeCount,
                collectCount,
                commentCount,
                ratingSum,
                ratingCount,
                ratingAvg,
                createdAt.atOffset(ZoneOffset.UTC),
                createdAt.atOffset(ZoneOffset.UTC));
        createdPostIds.add(postId);
        return postId;
    }

    private void bindPostTag(UUID postId, UUID tagId) {
        jdbcTemplate.update(
                "INSERT INTO post_tags (id, post_id, tag_id) VALUES (?, ?, ?)",
                UuidV7Generator.generate(),
                postId,
                tagId);
    }

    private void insertActivityLog(UUID userId, String actionType, UUID targetId, Instant createdAt) {
        jdbcTemplate.update(
                """
                INSERT INTO user_activity_logs (id, user_id, action_type, target_id, created_at)
                VALUES (?, ?, ?, ?, ?)
                """,
                UuidV7Generator.generate(),
                userId,
                actionType,
                targetId,
                createdAt.atOffset(ZoneOffset.UTC));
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
