package com.landfall.module.stat.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.landfall.common.activity.ActivityAction;
import com.landfall.common.activity.ActivityLogRecorder;
import com.landfall.support.AbstractIntegrationTest;
import com.landfall.support.BusinessApiFixture;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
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
class StatOverviewIT extends AbstractIntegrationTest {

    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");

    private final MockMvc mockMvc;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbcTemplate;
    private final BusinessApiFixture fixture;
    private final List<UUID> createdPostIds = new ArrayList<>();
    private final List<UUID> createdTagIds = new ArrayList<>();
    private final List<UUID> createdUserIds = new ArrayList<>();
    private final List<UUID> createdRoleIds = new ArrayList<>();

    @Autowired
    StatOverviewIT(
            MockMvc mockMvc,
            ObjectMapper objectMapper,
            JdbcTemplate jdbcTemplate,
            ActivityLogRecorder activityLogRecorder) {
        this.mockMvc = mockMvc;
        this.objectMapper = objectMapper;
        this.jdbcTemplate = jdbcTemplate;
        this.fixture = new BusinessApiFixture(mockMvc, objectMapper, jdbcTemplate, activityLogRecorder);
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
        for (UUID roleId : createdRoleIds) {
            jdbcTemplate.update("DELETE FROM sys_role WHERE id = ?", roleId);
        }
        createdRoleIds.clear();
        fixture.cleanup();
    }

    @Test
    void overview_enforcesAuthAdminAccessAndStatViewPermissionMatrix() throws Exception {
        mockMvc.perform(get("/api/v1/admin/stats/overview"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(20001));

        mockMvc.perform(get("/api/v1/admin/stats/overview").header(HttpHeaders.AUTHORIZATION, "Bearer forged-token"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(20006));

        UUID normalUserId = registerUser("stat_norm_");
        String normalToken = login(accountOf(normalUserId), "Pass123456");
        mockMvc.perform(get("/api/v1/admin/stats/overview").header(HttpHeaders.AUTHORIZATION, bearer(normalToken)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(20007));

        // 仅含 admin:access 但缺少 admin:stat:view 的角色返回 403 + 20003
        UUID limitedRoleId = createRoleWithPermissions("ROLE_STAT_LIMITED_" + suffix(), List.of("admin:access"));
        UUID limitedUserId = registerUser("stat_lim_");
        bindRole(limitedUserId, limitedRoleId);
        String limitedToken = login(accountOf(limitedUserId), "Pass123456");
        mockMvc.perform(get("/api/v1/admin/stats/overview").header(HttpHeaders.AUTHORIZATION, bearer(limitedToken)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(20003));

        // ROLE_MODERATOR 具备 admin:access 与 admin:stat:view，允许查看
        UUID modUserId = registerUser("stat_mod_");
        fixture.assignRoleCodes(modUserId, "ROLE_MODERATOR");
        String modToken = login(accountOf(modUserId), "Pass123456");
        mockMvc.perform(get("/api/v1/admin/stats/overview").header(HttpHeaders.AUTHORIZATION, bearer(modToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.dailyTrends.length()").value(7))
                .andExpect(jsonPath("$.data.dailyTrends[0].postCount").isNumber())
                .andExpect(jsonPath("$.data.activeUsers").isArray())
                .andExpect(jsonPath("$.data.contentTypeDistribution.length()").value(3));
    }

    @Test
    void overview_aggregatesRealtimeRegistrationsDeduplicatedDauSoftDeletesAndShanghaiBuckets() throws Exception {
        String adminToken = login("admin", "Admin123456");
        OverviewSnapshot baseline = fetchOverview(adminToken);
        LocalDate today = baseline.asOfDate();

        assertEquals(7, baseline.dailyTrends().size());
        assertEquals(today.minusDays(6), baseline.dailyTrends().getFirst().date());
        assertEquals(today, baseline.dailyTrends().getLast().date());

        // 1. 新注册用户实时计入总用户数与今日新增，但不直接增加今日 DAU
        UUID todayUserId = registerUser("stat_today_");
        OverviewSnapshot afterRegister = fetchOverview(adminToken);
        assertEquals(baseline.totalUsers() + 1, afterRegister.totalUsers());
        assertEquals(baseline.todayNewUsers() + 1, afterRegister.todayNewUsers());
        assertEquals(baseline.todayDau(), afterRegister.todayDau());
        assertEquals(
                afterRegister.todayNewUsers(),
                afterRegister.dailyTrends().getLast().newUsers());

        // 2. 同日多次登录去重，仅使今日 DAU +1
        String todayUsername = accountOf(todayUserId);
        login(todayUsername, "Pass123456");
        login(todayUsername, "Pass123456");
        OverviewSnapshot afterLogin = fetchOverview(adminToken);
        assertEquals(baseline.todayDau() + 1, afterLogin.todayDau());
        assertEquals(afterLogin.todayDau(), afterLogin.dailyTrends().getLast().dau());

        // 3. 软删用户不再计入总用户数与新增注册数
        fixture.softDeleteUserAsAdmin(todayUserId);
        OverviewSnapshot afterSoftDelete = fetchOverview(adminToken);
        assertEquals(baseline.totalUsers(), afterSoftDelete.totalUsers());
        assertEquals(baseline.todayNewUsers(), afterSoftDelete.todayNewUsers());

        // 4. 历史跨日窗口按 Asia/Shanghai 归日（含 00:15 +08:00 跨 UTC 零点边界）并排除 8 天前记录
        LocalDate threeDaysAgo = today.minusDays(3);
        LocalDate oneDayAgo = today.minusDays(1);
        LocalDate eightDaysAgo = today.minusDays(8);

        UUID historicalUserId = registerUser("stat_hist_");
        Instant threeDaysAgoEarlyShanghai =
                threeDaysAgo.atTime(0, 15).atZone(SHANGHAI).toInstant();
        fixture.backdateUserCreatedAt(historicalUserId, threeDaysAgoEarlyShanghai);
        fixture.recordActivityAt(historicalUserId, ActivityAction.LOGIN, null, threeDaysAgoEarlyShanghai);
        fixture.recordActivityAt(
                historicalUserId,
                ActivityAction.POST_CREATE,
                null,
                threeDaysAgo.atTime(23, 50).atZone(SHANGHAI).toInstant());
        fixture.recordActivityAt(
                historicalUserId,
                ActivityAction.LOGIN,
                null,
                oneDayAgo.atTime(23, 45).atZone(SHANGHAI).toInstant());
        // 00:20 +08:00 跨 UTC 零点（UTC 为前一日 16:20），仍须归入 Asia/Shanghai 的 oneDayAgo 当日发帖数
        fixture.recordActivityAt(
                historicalUserId,
                ActivityAction.POST_CREATE,
                null,
                oneDayAgo.atTime(0, 20).atZone(SHANGHAI).toInstant());

        UUID outsideWindowUserId = registerUser("stat_old_");
        Instant eightDaysAgoNoon = eightDaysAgo.atTime(12, 0).atZone(SHANGHAI).toInstant();
        fixture.backdateUserCreatedAt(outsideWindowUserId, eightDaysAgoNoon);
        fixture.recordActivityAt(outsideWindowUserId, ActivityAction.LOGIN, null, eightDaysAgoNoon);
        fixture.recordActivityAt(outsideWindowUserId, ActivityAction.POST_CREATE, null, eightDaysAgoNoon);

        OverviewSnapshot afterHistory = fetchOverview(adminToken);
        assertEquals(baseline.totalUsers() + 2, afterHistory.totalUsers());
        assertEquals(baseline.todayNewUsers(), afterHistory.todayNewUsers());

        Map<LocalDate, DailyTrendPoint> baselineByDate = indexByDate(baseline.dailyTrends());
        Map<LocalDate, DailyTrendPoint> actualByDate = indexByDate(afterHistory.dailyTrends());

        assertEquals(
                baselineByDate.get(threeDaysAgo).newUsers() + 1,
                actualByDate.get(threeDaysAgo).newUsers());
        assertEquals(
                baselineByDate.get(threeDaysAgo).dau() + 1,
                actualByDate.get(threeDaysAgo).dau());
        assertEquals(
                baselineByDate.get(oneDayAgo).dau() + 1,
                actualByDate.get(oneDayAgo).dau());
        assertEquals(7, afterHistory.dailyTrends().size());

        // 发帖趋势：仅 POST_CREATE 计入，按 Asia/Shanghai 归日，窗口外（8 天前）记录与其余日期保持不变
        assertEquals(
                baselineByDate.get(threeDaysAgo).postCount() + 1,
                actualByDate.get(threeDaysAgo).postCount());
        assertEquals(
                baselineByDate.get(oneDayAgo).postCount() + 1,
                actualByDate.get(oneDayAgo).postCount());
        for (LocalDate date : baselineByDate.keySet()) {
            if (!date.equals(threeDaysAgo) && !date.equals(oneDayAgo)) {
                assertEquals(
                        baselineByDate.get(date).postCount(),
                        actualByDate.get(date).postCount(),
                        "非目标日期发帖数不应变化: " + date);
            }
        }
    }

    @Test
    void overview_ranksTopEightActiveUsersExcludesSoftDeletedAndBackfillsNextActiveUser() throws Exception {
        String adminToken = login("admin", "Admin123456");
        OverviewSnapshot baseline = fetchOverview(adminToken);
        LocalDate today = baseline.asOfDate();
        // 全部 *IT 共享同一临时库，admin 等账号已有登录流水，测试用户行为数统一抬高到现有榜首之上。
        int boost = (int) baseline.activeUsers().stream()
                        .mapToLong(ActiveUserPoint::actionCount)
                        .max()
                        .orElse(0L)
                + 5;

        UUID deletedTop = registerUser("stat_rank_del_");
        insertWindowActivityLogs(deletedTop, boost + 20, today);
        fixture.softDeleteUserAsAdmin(deletedTop);

        List<UUID> ranked = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            UUID userId = registerUser("stat_rank_" + i + "_");
            insertWindowActivityLogs(userId, boost + 19 - i, today);
            ranked.add(userId);
        }
        UUID tiedA = registerUser("stat_rank_ta_");
        UUID tiedB = registerUser("stat_rank_tb_");
        insertWindowActivityLogs(tiedA, boost + 12, today);
        insertWindowActivityLogs(tiedB, boost + 12, today);
        List<UUID> tiedOrder = new ArrayList<>(List.of(tiedA, tiedB));
        tiedOrder.sort(UUID::compareTo);

        UUID ninth = registerUser("stat_rank_9_");
        insertWindowActivityLogs(ninth, boost + 10, today);
        // 8 天前的窗口外流水不参与计数
        Instant eightDaysAgoNoon =
                today.minusDays(8).atTime(12, 0).atZone(SHANGHAI).toInstant();
        for (int i = 0; i < 30; i++) {
            fixture.recordActivityAt(ninth, ActivityAction.LOGIN, null, eightDaysAgoNoon.plusSeconds(i));
        }

        OverviewSnapshot actual = fetchOverview(adminToken);
        List<ActiveUserPoint> expected = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            expected.add(new ActiveUserPoint(ranked.get(i), nicknameOf(ranked.get(i)), boost + 19 - i));
        }
        for (UUID tiedId : tiedOrder) {
            expected.add(new ActiveUserPoint(tiedId, nicknameOf(tiedId), boost + 12));
        }
        assertEquals(8, actual.activeUsers().size());
        assertFalse(actual.activeUsers().stream().anyMatch(item -> item.userId().equals(deletedTop)));
        assertEquals(expected, actual.activeUsers());

        // 再软删榜首后，第 9 名递补进入 Top 8，列表长度仍为 8
        fixture.softDeleteUserAsAdmin(ranked.getFirst());
        OverviewSnapshot afterDelete = fetchOverview(adminToken);
        assertEquals(8, afterDelete.activeUsers().size());
        assertFalse(afterDelete.activeUsers().stream()
                .anyMatch(item -> item.userId().equals(ranked.getFirst())));
        ActiveUserPoint last = afterDelete.activeUsers().getLast();
        assertEquals(new ActiveUserPoint(ninth, nicknameOf(ninth), boost + 10), last);
    }

    @Test
    void overview_aggregatesPublishedPostsTopTagsContentTypeDistributionAndTopRatedPosts() throws Exception {
        String adminToken = login("admin", "Admin123456");
        OverviewSnapshot baseline = fetchOverview(adminToken);

        UUID authorId = registerUser("stat_author_");
        String authorToken = fixture.loginUser(authorId);
        String authorNickname = fixture.nicknameOf(authorId);

        String runSuffix = suffix();
        String tagAlpha = "stat_alpha_" + runSuffix;
        String tagBeta = "stat_beta_" + runSuffix;
        String tagGamma = "stat_gamma_" + runSuffix;

        List<String> raterTokens = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            UUID raterId = registerUser("stat_rater_" + i + "_");
            raterTokens.add(fixture.loginUser(raterId));
        }

        BusinessApiFixture.UploadedAsset imageAsset = fixture.uploadImage(authorToken);
        BusinessApiFixture.UploadedAsset videoAsset = fixture.uploadVideo(authorToken);
        BusinessApiFixture.UploadedAsset takedownVideoAsset = fixture.uploadVideo(authorToken);
        BusinessApiFixture.UploadedAsset deletedImageAsset = fixture.uploadImage(authorToken);
        BusinessApiFixture.UploadedAsset friendsImageAsset = fixture.uploadImage(authorToken);

        UUID textRatedPostId = createPost(authorToken, "岛屿手记", List.of(tagAlpha, tagBeta), List.of());
        UUID imageRatedPostId = createPost(authorToken, "礁石日出图集", List.of(tagAlpha), List.of(imageAsset.assetId()));
        UUID videoRatedPostId =
                createPost(authorToken, "浪潮延时短片", List.of(tagAlpha, tagGamma), List.of(videoAsset.assetId()));
        UUID unratedTextPostId = createPost(authorToken, "无评分草稿笔记", List.of(tagBeta), List.of());
        UUID takedownVideoPostId =
                createPost(authorToken, "已下架高分视频", List.of(tagGamma), List.of(takedownVideoAsset.assetId()));
        UUID deletedImagePostId = createPost(authorToken, "已删除高分图文", List.of(), List.of(deletedImageAsset.assetId()));
        // PRIVATE 与 FRIENDS 作品即使处于 PUBLISHED 也不计入统计看板任何口径
        UUID privateRatedPostId = createPost(authorToken, "私密高分手记", List.of(tagAlpha), List.of());
        UUID friendsRatedPostId =
                createPost(authorToken, "好友高分图集", List.of(tagBeta), List.of(friendsImageAsset.assetId()));

        UUID tagAlphaId = fixture.tagIdByName(tagAlpha);
        UUID tagBetaId = fixture.tagIdByName(tagBeta);
        UUID tagGammaId = fixture.tagIdByName(tagGamma);
        createdTagIds.add(tagAlphaId);
        createdTagIds.add(tagBetaId);
        createdTagIds.add(tagGammaId);

        fixture.ratePost(raterTokens.get(0), textRatedPostId, 5);
        fixture.ratePost(raterTokens.get(1), textRatedPostId, 4);
        fixture.ratePost(raterTokens.get(0), imageRatedPostId, 5);
        fixture.ratePost(raterTokens.get(1), imageRatedPostId, 4);
        fixture.ratePost(raterTokens.get(2), imageRatedPostId, 5);
        fixture.ratePost(raterTokens.get(3), imageRatedPostId, 4);
        fixture.ratePost(raterTokens.get(0), videoRatedPostId, 5);

        fixture.likePost(raterTokens.get(0), textRatedPostId);
        fixture.likePost(raterTokens.get(1), textRatedPostId);
        fixture.likePost(raterTokens.get(2), textRatedPostId);
        fixture.likePost(raterTokens.get(0), imageRatedPostId);
        fixture.likePost(raterTokens.get(4), imageRatedPostId);
        fixture.likePost(raterTokens.get(1), videoRatedPostId);

        for (UUID hiddenPost :
                List.of(takedownVideoPostId, deletedImagePostId, privateRatedPostId, friendsRatedPostId)) {
            for (int i = 0; i < 4; i++) {
                fixture.ratePost(raterTokens.get(i), hiddenPost, 5);
                fixture.likePost(raterTokens.get(i), hiddenPost);
            }
        }

        fixture.updatePost(
                authorToken, privateRatedPostId, "私密高分手记", "测试正文内容：私密高分手记", "PRIVATE", List.of(tagAlpha), List.of());
        fixture.updatePost(
                authorToken,
                friendsRatedPostId,
                "好友高分图集",
                "测试正文内容：好友高分图集",
                "FRIENDS",
                List.of(tagBeta),
                List.of(friendsImageAsset.assetId()));
        fixture.takedownPostAsAdmin(takedownVideoPostId);
        fixture.deletePost(authorToken, deletedImagePostId);

        OverviewSnapshot actual = fetchOverview(adminToken);

        // 1. 仅统计 PUBLISHED 且 PUBLIC 的作品（排除 TAKEDOWN、DELETED、PRIVATE 与 FRIENDS）
        assertEquals(baseline.totalPosts() + 4, actual.totalPosts());

        // 2. 内容类型占比固定按 TEXT / IMAGE / VIDEO 返回并精确递增
        assertEquals(
                List.of("TEXT", "IMAGE", "VIDEO"),
                actual.contentTypeDistribution().stream()
                        .map(ContentTypePoint::contentType)
                        .toList());
        Map<String, Long> baseTypes = indexByType(baseline.contentTypeDistribution());
        Map<String, Long> actualTypes = indexByType(actual.contentTypeDistribution());
        assertEquals(baseTypes.get("TEXT") + 2, actualTypes.get("TEXT"));
        assertEquals(baseTypes.get("IMAGE") + 1, actualTypes.get("IMAGE"));
        assertEquals(baseTypes.get("VIDEO") + 1, actualTypes.get("VIDEO"));

        // 3. 热门标签仅计入 PUBLISHED 且 PUBLIC 作品，按作品数倒序（alpha=3, beta=2, gamma=1）
        List<TagPoint> ourTags = actual.topTags().stream()
                .filter(tag -> tag.name().endsWith(runSuffix))
                .toList();
        assertEquals(
                List.of(
                        new TagPoint(tagAlphaId, tagAlpha, 3L),
                        new TagPoint(tagBetaId, tagBeta, 2L),
                        new TagPoint(tagGammaId, tagGamma, 1L)),
                ourTags);

        // 4. 高分作品榜：排除未评分与非公开/已下架/已删作品，按 rating_avg DESC, rating_count DESC 排序
        List<TopRatedPoint> ourTopRated = actual.topRatedPosts().stream()
                .filter(item -> item.postId().equals(videoRatedPostId)
                        || item.postId().equals(imageRatedPostId)
                        || item.postId().equals(textRatedPostId))
                .toList();
        assertEquals(
                List.of(
                        new TopRatedPoint(
                                videoRatedPostId, "浪潮延时短片", authorNickname, "VIDEO", new BigDecimal("5.00"), 1, 1),
                        new TopRatedPoint(
                                imageRatedPostId, "礁石日出图集", authorNickname, "IMAGE", new BigDecimal("4.50"), 4, 2),
                        new TopRatedPoint(
                                textRatedPostId, "岛屿手记", authorNickname, "TEXT", new BigDecimal("4.50"), 2, 3)),
                ourTopRated);
        assertFalse(actual.topRatedPosts().stream()
                .anyMatch(item -> item.postId().equals(unratedTextPostId)
                        || item.postId().equals(takedownVideoPostId)
                        || item.postId().equals(deletedImagePostId)
                        || item.postId().equals(privateRatedPostId)
                        || item.postId().equals(friendsRatedPostId)));
    }

    private OverviewSnapshot fetchOverview(String token) throws Exception {
        MvcResult result = mockMvc.perform(
                        get("/api/v1/admin/stats/overview").header(HttpHeaders.AUTHORIZATION, bearer(token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andReturn();
        JsonNode data =
                objectMapper.readTree(result.getResponse().getContentAsString()).path("data");
        List<DailyTrendPoint> trends = new ArrayList<>();
        for (JsonNode item : data.path("dailyTrends")) {
            trends.add(new DailyTrendPoint(
                    LocalDate.parse(item.path("date").asText()),
                    item.path("newUsers").asLong(),
                    item.path("dau").asLong(),
                    item.path("postCount").asLong()));
        }
        List<ActiveUserPoint> activeUsers = new ArrayList<>();
        for (JsonNode item : data.path("activeUsers")) {
            activeUsers.add(new ActiveUserPoint(
                    UUID.fromString(item.path("userId").asText()),
                    item.path("nickname").asText(),
                    item.path("actionCount").asLong()));
        }
        List<TagPoint> topTags = new ArrayList<>();
        for (JsonNode item : data.path("topTags")) {
            topTags.add(new TagPoint(
                    UUID.fromString(item.path("tagId").asText()),
                    item.path("name").asText(),
                    item.path("postCount").asLong()));
        }
        List<ContentTypePoint> contentTypes = new ArrayList<>();
        for (JsonNode item : data.path("contentTypeDistribution")) {
            contentTypes.add(new ContentTypePoint(
                    item.path("contentType").asText(), item.path("count").asLong()));
        }
        List<TopRatedPoint> topRatedPosts = new ArrayList<>();
        for (JsonNode item : data.path("topRatedPosts")) {
            topRatedPosts.add(new TopRatedPoint(
                    UUID.fromString(item.path("postId").asText()),
                    item.path("title").asText(),
                    item.path("authorNickname").asText(),
                    item.path("contentType").asText(),
                    item.path("ratingAvg").decimalValue(),
                    item.path("ratingCount").asInt(),
                    item.path("likeCount").asInt()));
        }
        return new OverviewSnapshot(
                data.path("totalUsers").asLong(),
                data.path("todayNewUsers").asLong(),
                data.path("todayDau").asLong(),
                LocalDate.parse(data.path("asOfDate").asText()),
                trends,
                data.path("totalPosts").asLong(),
                topTags,
                contentTypes,
                topRatedPosts,
                activeUsers);
    }

    private UUID createPost(String authorToken, String title, List<String> tagNames, List<UUID> assetIds)
            throws Exception {
        UUID postId = fixture.createPost(authorToken, title, "测试正文内容：" + title, "PUBLIC", tagNames, assetIds);
        createdPostIds.add(postId);
        return postId;
    }

    private String nicknameOf(UUID userId) {
        return fixture.nicknameOf(userId);
    }

    private void insertWindowActivityLogs(UUID userId, int count, LocalDate today) {
        ActivityAction[] actions = {
            ActivityAction.POST_CREATE, ActivityAction.LOGIN, ActivityAction.COMMENT_CREATE, ActivityAction.POST_LIKE
        };
        Instant base = today.atTime(12, 0).atZone(SHANGHAI).toInstant();
        for (int i = 0; i < count; i++) {
            fixture.recordActivityAt(userId, actions[i % actions.length], null, base.minusSeconds(i * 60L));
        }
    }

    private UUID createRoleWithPermissions(String code, List<String> permissionCodes) throws Exception {
        UUID roleId = fixture.createRole(code, permissionCodes);
        createdRoleIds.add(roleId);
        return roleId;
    }

    private void bindRole(UUID userId, UUID roleId) throws Exception {
        fixture.replaceUserRoles(userId, List.of(roleId));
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

    private static Map<LocalDate, DailyTrendPoint> indexByDate(List<DailyTrendPoint> trends) {
        Map<LocalDate, DailyTrendPoint> map = new HashMap<>();
        for (DailyTrendPoint point : trends) {
            map.put(point.date(), point);
        }
        return map;
    }

    private static Map<String, Long> indexByType(List<ContentTypePoint> distribution) {
        Map<String, Long> map = new HashMap<>();
        for (ContentTypePoint point : distribution) {
            map.put(point.contentType(), point.count());
        }
        return map;
    }

    private static String bearer(String token) {
        return "Bearer " + token;
    }

    private static String suffix() {
        return BusinessApiFixture.suffix();
    }

    private record OverviewSnapshot(
            long totalUsers,
            long todayNewUsers,
            long todayDau,
            LocalDate asOfDate,
            List<DailyTrendPoint> dailyTrends,
            long totalPosts,
            List<TagPoint> topTags,
            List<ContentTypePoint> contentTypeDistribution,
            List<TopRatedPoint> topRatedPosts,
            List<ActiveUserPoint> activeUsers) {}

    private record DailyTrendPoint(LocalDate date, long newUsers, long dau, long postCount) {}

    private record ActiveUserPoint(UUID userId, String nickname, long actionCount) {}

    private record TagPoint(UUID tagId, String name, long postCount) {}

    private record ContentTypePoint(String contentType, long count) {}

    private record TopRatedPoint(
            UUID postId,
            String title,
            String authorNickname,
            String contentType,
            BigDecimal ratingAvg,
            int ratingCount,
            int likeCount) {
        private TopRatedPoint {
            ratingAvg = ratingAvg.setScale(2, RoundingMode.HALF_UP);
        }
    }
}
