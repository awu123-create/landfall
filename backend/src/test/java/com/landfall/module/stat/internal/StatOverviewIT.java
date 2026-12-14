package com.landfall.module.stat.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.landfall.common.id.UuidV7Generator;
import com.landfall.support.AbstractIntegrationTest;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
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
    private final List<UUID> createdPostIds = new ArrayList<>();
    private final List<UUID> createdTagIds = new ArrayList<>();
    private final List<UUID> createdUserIds = new ArrayList<>();
    private final List<UUID> createdRoleIds = new ArrayList<>();

    @Autowired
    StatOverviewIT(MockMvc mockMvc, ObjectMapper objectMapper, JdbcTemplate jdbcTemplate) {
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
        deleteUsersCascade(jdbcTemplate, createdUserIds);
        createdUserIds.clear();
        for (UUID roleId : createdRoleIds) {
            jdbcTemplate.update("DELETE FROM sys_role WHERE id = ?", roleId);
        }
        createdRoleIds.clear();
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
        UUID modRoleId =
                jdbcTemplate.queryForObject("SELECT id FROM sys_role WHERE code = 'ROLE_MODERATOR'", UUID.class);
        bindRole(modUserId, modRoleId);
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
        jdbcTemplate.update("UPDATE sys_user SET deleted_at = now() WHERE id = ?", todayUserId);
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
        jdbcTemplate.update(
                "UPDATE sys_user SET created_at = ? WHERE id = ?",
                threeDaysAgoEarlyShanghai.atOffset(ZoneOffset.UTC),
                historicalUserId);
        insertActivityLog(historicalUserId, "LOGIN", threeDaysAgoEarlyShanghai);
        insertActivityLog(
                historicalUserId,
                "POST_CREATE",
                threeDaysAgo.atTime(23, 50).atZone(SHANGHAI).toInstant());
        insertActivityLog(
                historicalUserId,
                "LOGIN",
                oneDayAgo.atTime(23, 45).atZone(SHANGHAI).toInstant());
        // 00:20 +08:00 跨 UTC 零点（UTC 为前一日 16:20），仍须归入 Asia/Shanghai 的 oneDayAgo 当日发帖数
        insertActivityLog(
                historicalUserId,
                "POST_CREATE",
                oneDayAgo.atTime(0, 20).atZone(SHANGHAI).toInstant());

        UUID outsideWindowUserId = registerUser("stat_old_");
        Instant eightDaysAgoNoon = eightDaysAgo.atTime(12, 0).atZone(SHANGHAI).toInstant();
        jdbcTemplate.update(
                "UPDATE sys_user SET created_at = ? WHERE id = ?",
                eightDaysAgoNoon.atOffset(ZoneOffset.UTC),
                outsideWindowUserId);
        insertActivityLog(outsideWindowUserId, "LOGIN", eightDaysAgoNoon);
        insertActivityLog(outsideWindowUserId, "POST_CREATE", eightDaysAgoNoon);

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
        jdbcTemplate.update("UPDATE sys_user SET deleted_at = now() WHERE id = ?", deletedTop);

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
            insertActivityLog(ninth, "LOGIN", eightDaysAgoNoon.plusSeconds(i));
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
        jdbcTemplate.update("UPDATE sys_user SET deleted_at = now() WHERE id = ?", ranked.getFirst());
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
        String authorNickname =
                jdbcTemplate.queryForObject("SELECT nickname FROM sys_user WHERE id = ?", String.class, authorId);

        String runSuffix = suffix();
        String tagAlpha = "stat_alpha_" + runSuffix;
        String tagBeta = "stat_beta_" + runSuffix;
        String tagGamma = "stat_gamma_" + runSuffix;
        UUID tagAlphaId = insertTag(tagAlpha);
        UUID tagBetaId = insertTag(tagBeta);
        UUID tagGammaId = insertTag(tagGamma);

        UUID textRatedPostId = insertPost(authorId, "岛屿手记", "TEXT", "PUBLISHED", new BigDecimal("4.80"), 5, 10);
        UUID imageRatedPostId = insertPost(authorId, "礁石日出图集", "IMAGE", "PUBLISHED", new BigDecimal("4.80"), 8, 3);
        UUID videoRatedPostId = insertPost(authorId, "浪潮延时短片", "VIDEO", "PUBLISHED", new BigDecimal("4.95"), 2, 1);
        UUID unratedTextPostId = insertPost(authorId, "无评分草稿笔记", "TEXT", "PUBLISHED", BigDecimal.ZERO, 0, 20);
        UUID takedownVideoPostId = insertPost(authorId, "已下架高分视频", "VIDEO", "TAKEDOWN", new BigDecimal("5.00"), 99, 50);
        insertPost(authorId, "已删除高分图文", "IMAGE", "DELETED", new BigDecimal("5.00"), 50, 40);
        // PRIVATE 与 FRIENDS 作品即使处于 PUBLISHED 也不计入统计看板任何口径
        UUID privateRatedPostId =
                insertPost(authorId, "私密高分手记", "TEXT", "PUBLISHED", new BigDecimal("5.00"), 99, 99, "PRIVATE");
        UUID friendsRatedPostId =
                insertPost(authorId, "好友高分图集", "IMAGE", "PUBLISHED", new BigDecimal("4.99"), 50, 50, "FRIENDS");

        bindPostTag(textRatedPostId, tagAlphaId);
        bindPostTag(textRatedPostId, tagBetaId);
        bindPostTag(imageRatedPostId, tagAlphaId);
        bindPostTag(videoRatedPostId, tagAlphaId);
        bindPostTag(videoRatedPostId, tagGammaId);
        bindPostTag(unratedTextPostId, tagBetaId);
        bindPostTag(takedownVideoPostId, tagGammaId);
        bindPostTag(privateRatedPostId, tagAlphaId);
        bindPostTag(friendsRatedPostId, tagBetaId);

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

        // 3. 热门标签仅计入 PUBLISHED 作品，按作品数倒序（alpha=3, beta=2, gamma=1）
        List<TagPoint> ourTags = actual.topTags().stream()
                .filter(tag -> tag.name().endsWith(runSuffix))
                .toList();
        assertEquals(
                List.of(
                        new TagPoint(tagAlphaId, tagAlpha, 3L),
                        new TagPoint(tagBetaId, tagBeta, 2L),
                        new TagPoint(tagGammaId, tagGamma, 1L)),
                ourTags);

        // 4. 高分作品榜：排除未评分、TAKEDOWN 与 DELETED，按 rating_avg DESC, rating_count DESC 排序
        List<TopRatedPoint> ourTopRated = actual.topRatedPosts().stream()
                .filter(item -> item.postId().equals(videoRatedPostId)
                        || item.postId().equals(imageRatedPostId)
                        || item.postId().equals(textRatedPostId))
                .toList();
        assertEquals(
                List.of(
                        new TopRatedPoint(
                                videoRatedPostId, "浪潮延时短片", authorNickname, "VIDEO", new BigDecimal("4.95"), 2, 1),
                        new TopRatedPoint(
                                imageRatedPostId, "礁石日出图集", authorNickname, "IMAGE", new BigDecimal("4.80"), 8, 3),
                        new TopRatedPoint(
                                textRatedPostId, "岛屿手记", authorNickname, "TEXT", new BigDecimal("4.80"), 5, 10)),
                ourTopRated);
        assertFalse(actual.topRatedPosts().stream()
                .anyMatch(item -> item.postId().equals(unratedTextPostId)
                        || item.postId().equals(takedownVideoPostId)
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

    private UUID insertTag(String name) {
        UUID tagId = UuidV7Generator.generate();
        jdbcTemplate.update("INSERT INTO tags (id, name) VALUES (?, ?)", tagId, name);
        createdTagIds.add(tagId);
        return tagId;
    }

    private UUID insertPost(
            UUID authorId,
            String title,
            String postType,
            String status,
            BigDecimal ratingAvg,
            int ratingCount,
            int likeCount) {
        return insertPost(authorId, title, postType, status, ratingAvg, ratingCount, likeCount, "PUBLIC");
    }

    private UUID insertPost(
            UUID authorId,
            String title,
            String postType,
            String status,
            BigDecimal ratingAvg,
            int ratingCount,
            int likeCount,
            String visibility) {
        UUID postId = UuidV7Generator.generate();
        String content = "TEXT".equals(postType) ? "测试正文内容：" + title : null;
        int ratingSum = ratingCount == 0
                ? 0
                : ratingAvg.multiply(BigDecimal.valueOf(ratingCount)).intValue();
        jdbcTemplate.update(
                """
                INSERT INTO posts (
                    id, author_id, title, content, post_type, visibility, status,
                    like_count, rating_sum, rating_count, rating_avg
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                postId,
                authorId,
                title,
                content,
                postType,
                visibility,
                status,
                likeCount,
                ratingSum,
                ratingCount,
                ratingAvg);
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

    private void insertWindowActivityLogs(UUID userId, int count, LocalDate today) {
        String[] actions = {"POST_CREATE", "LOGIN", "COMMENT_CREATE", "POST_LIKE"};
        Instant base = today.atTime(12, 0).atZone(SHANGHAI).toInstant();
        for (int i = 0; i < count; i++) {
            insertActivityLog(userId, actions[i % actions.length], base.minusSeconds(i * 60L));
        }
    }

    private String nicknameOf(UUID userId) {
        return jdbcTemplate.queryForObject("SELECT nickname FROM sys_user WHERE id = ?", String.class, userId);
    }

    private UUID createRoleWithPermissions(String code, List<String> permissionCodes) {
        UUID roleId = UuidV7Generator.generate();
        jdbcTemplate.update(
                "INSERT INTO sys_role (id, code, name, description, is_builtin) VALUES (?, ?, ?, ?, false)",
                roleId,
                code,
                code,
                "测试角色");
        createdRoleIds.add(roleId);
        for (String permCode : permissionCodes) {
            UUID permId =
                    jdbcTemplate.queryForObject("SELECT id FROM sys_permission WHERE code = ?", UUID.class, permCode);
            jdbcTemplate.update(
                    "INSERT INTO sys_role_permission (id, role_id, permission_id) VALUES (?, ?, ?)",
                    UuidV7Generator.generate(),
                    roleId,
                    permId);
        }
        return roleId;
    }

    private void bindRole(UUID userId, UUID roleId) {
        jdbcTemplate.update(
                "INSERT INTO sys_user_role (id, user_id, role_id) VALUES (?, ?, ?)",
                UuidV7Generator.generate(),
                userId,
                roleId);
    }

    private void insertActivityLog(UUID userId, String actionType, Instant createdAt) {
        jdbcTemplate.update(
                "INSERT INTO user_activity_logs (id, user_id, action_type, created_at) VALUES (?, ?, ?, ?)",
                UuidV7Generator.generate(),
                userId,
                actionType,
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
        return UuidV7Generator.generate().toString().replace("-", "").substring(24);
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
