package com.landfall.module.post.internal.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.landfall.support.AbstractIntegrationTest;
import com.landfall.support.BusinessApiFixture;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@AutoConfigureMockMvc
class PostRecommendationIT extends AbstractIntegrationTest {

    private final MockMvc mockMvc;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbcTemplate;
    private final BusinessApiFixture fixture;

    private final List<UUID> createdPostIds = new ArrayList<>();
    private final List<UUID> createdTagIds = new ArrayList<>();
    private final List<UUID> createdUserIds = new ArrayList<>();

    @Autowired
    PostRecommendationIT(MockMvc mockMvc, ObjectMapper objectMapper, JdbcTemplate jdbcTemplate) {
        this.mockMvc = mockMvc;
        this.objectMapper = objectMapper;
        this.jdbcTemplate = jdbcTemplate;
        this.fixture = new BusinessApiFixture(mockMvc, objectMapper, jdbcTemplate);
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
        deleteUsersCascade(jdbcTemplate, createdUserIds);
        createdUserIds.clear();
        fixture.cleanup();
    }

    @Test
    void recommendFeed_ranksByEngagementAndTimeDecayForGuests() throws Exception {
        UUID authorId = registerUser("rec_guest_author_");
        UUID firstLiker = registerUser("rec_guest_l1_");
        UUID secondLiker = registerUser("rec_guest_l2_");
        String firstLikerToken = fixture.loginUser(firstLiker);
        String secondLikerToken = fixture.loginUser(secondLiker);
        Instant now = Instant.now();

        UUID recentHot =
                createPost(authorId, "近期高互动作品", "PUBLIC", "PUBLISHED", List.of(), now.minus(Duration.ofHours(1)));
        UUID recentFresh =
                createPost(authorId, "近期冷启动新作", "PUBLIC", "PUBLISHED", List.of(), now.minus(Duration.ofHours(1)));
        UUID staleOld =
                createPost(authorId, "二十天前旧作品", "PUBLIC", "PUBLISHED", List.of(), now.minus(Duration.ofDays(20)));

        fixture.likePost(firstLikerToken, recentHot);
        fixture.likePost(secondLikerToken, recentHot);
        fixture.collectPost(firstLikerToken, recentHot);
        fixture.likePost(firstLikerToken, staleOld);

        List<UUID> ranked = fetchRecommendedIds(null, 1, 20).stream()
                .filter(id -> id.equals(recentHot) || id.equals(recentFresh) || id.equals(staleOld))
                .toList();

        assertEquals(List.of(recentHot, recentFresh, staleOld), ranked);
    }

    @Test
    void recommendFeed_personalizesByUserTagAffinityAndRecordsPostCreateActivity() throws Exception {
        UUID authorId = registerUser("rec_pers_author_");
        UUID viewerId = registerUser("rec_pers_viewer_");
        UUID firstLiker = registerUser("rec_pers_l1_");
        UUID secondLiker = registerUser("rec_pers_l2_");
        UUID thirdLiker = registerUser("rec_pers_l3_");
        String viewerToken = fixture.loginUser(viewerId);
        String firstLikerToken = fixture.loginUser(firstLiker);
        String secondLikerToken = fixture.loginUser(secondLiker);
        String thirdLikerToken = fixture.loginUser(thirdLiker);

        String tagSuffix = suffix();
        String photoTagName = "rec_photo_" + tagSuffix;
        String foodTagName = "rec_food_" + tagSuffix;

        Instant oneHourAgo = Instant.now().minus(Duration.ofHours(1));
        UUID seedPhotoPost = createPost(
                authorId,
                "历史摄影交互样本",
                "PUBLIC",
                "PUBLISHED",
                List.of(photoTagName),
                Instant.now().minus(Duration.ofDays(3)));
        UUID targetPhotoPost =
                createPost(authorId, "海岛星轨摄影新作", "PUBLIC", "PUBLISHED", List.of(photoTagName), oneHourAgo);
        UUID popularFoodPost =
                createPost(authorId, "渔港海鲜探店笔记", "PUBLIC", "PUBLISHED", List.of(foodTagName), oneHourAgo);

        // 真实互动产生近期摄影标签偏好流水
        fixture.collectPost(viewerToken, seedPhotoPost);
        fixture.likePost(viewerToken, seedPhotoPost);

        fixture.likePost(firstLikerToken, targetPhotoPost);
        fixture.likePost(firstLikerToken, popularFoodPost);
        fixture.likePost(secondLikerToken, popularFoodPost);
        fixture.likePost(thirdLikerToken, popularFoodPost);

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
        UUID createdPostId = fixture.createPost(
                viewerToken, "发帖流水验证", "测试发帖同时写入 POST_CREATE 活跃行为流水", "PUBLIC", List.of(photoTagName), List.of());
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
        UUID firstLiker = registerUser("rec_vis_l1_");
        UUID secondLiker = registerUser("rec_vis_l2_");
        UUID thirdLiker = registerUser("rec_vis_l3_");
        UUID fourthLiker = registerUser("rec_vis_l4_");
        String otherViewerToken = fixture.loginUser(otherViewerId);
        String authorToken = fixture.loginUser(authorId);
        List<String> likerTokens = List.of(
                fixture.loginUser(firstLiker),
                fixture.loginUser(secondLiker),
                fixture.loginUser(thirdLiker),
                fixture.loginUser(fourthLiker));
        Instant oneHourAgo = Instant.now().minus(Duration.ofHours(1));

        UUID publicOne = createPost(authorId, "公开推荐一", "PUBLIC", "PUBLISHED", List.of(), oneHourAgo);
        UUID publicTwo = createPost(authorId, "公开推荐二", "PUBLIC", "PUBLISHED", List.of(), oneHourAgo);
        UUID publicThree = createPost(authorId, "公开推荐三", "PUBLIC", "PUBLISHED", List.of(), oneHourAgo);
        UUID privateHuge = createPost(authorId, "私密高赞作品", "PUBLIC", "PUBLISHED", List.of(), oneHourAgo);
        UUID friendsHuge = createPost(authorId, "好友高赞作品", "PUBLIC", "PUBLISHED", List.of(), oneHourAgo);
        UUID takedownHuge = createPost(authorId, "下架高赞作品", "PUBLIC", "PUBLISHED", List.of(), oneHourAgo);

        fixture.likePost(likerTokens.get(0), publicOne);
        fixture.likePost(likerTokens.get(1), publicOne);
        fixture.likePost(likerTokens.get(0), publicTwo);
        for (String token : likerTokens) {
            fixture.likePost(token, privateHuge);
            fixture.likePost(token, friendsHuge);
            fixture.likePost(token, takedownHuge);
        }

        fixture.updatePost(authorToken, privateHuge, "私密高赞作品", "推荐排序集成测试正文：私密高赞作品", "PRIVATE", List.of(), List.of());
        fixture.updatePost(authorToken, friendsHuge, "好友高赞作品", "推荐排序集成测试正文：好友高赞作品", "FRIENDS", List.of(), List.of());
        fixture.takedownPostAsAdmin(takedownHuge);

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

    private UUID createPost(
            UUID authorId, String title, String visibility, String status, List<String> tagNames, Instant createdAt)
            throws Exception {
        UUID postId = fixture.createPostWithState(
                authorId, title, "推荐排序集成测试正文：" + title, visibility, status, tagNames, List.of());
        createdPostIds.add(postId);
        if (createdAt != null) {
            fixture.backdatePostCreatedAt(postId, createdAt);
        }
        return postId;
    }

    private UUID registerUser(String usernamePrefix) throws Exception {
        UUID userId = fixture.registerUser(usernamePrefix);
        createdUserIds.add(userId);
        return userId;
    }

    private static String bearer(String token) {
        return "Bearer " + token;
    }

    private static String suffix() {
        return BusinessApiFixture.suffix();
    }
}
