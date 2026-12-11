package com.landfall.module.moderation.internal;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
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

@AutoConfigureMockMvc
class SensitiveWordModerationIT extends AbstractIntegrationTest {

    private final MockMvc mockMvc;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbcTemplate;
    private final List<UUID> createdWordIds = new ArrayList<>();
    private final List<UUID> createdPostIds = new ArrayList<>();
    private final List<UUID> createdUserIds = new ArrayList<>();
    private final List<UUID> createdRoleIds = new ArrayList<>();

    @Autowired
    SensitiveWordModerationIT(MockMvc mockMvc, ObjectMapper objectMapper, JdbcTemplate jdbcTemplate) {
        this.mockMvc = mockMvc;
        this.objectMapper = objectMapper;
        this.jdbcTemplate = jdbcTemplate;
    }

    @AfterEach
    void cleanup() {
        for (UUID postId : createdPostIds) {
            jdbcTemplate.update("DELETE FROM posts WHERE id = ?::uuid", postId.toString());
        }
        createdPostIds.clear();
        for (UUID wordId : createdWordIds) {
            jdbcTemplate.update("DELETE FROM sensitive_words WHERE id = ?::uuid", wordId.toString());
        }
        createdWordIds.clear();
        for (UUID userId : createdUserIds) {
            jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?::uuid", userId.toString());
        }
        createdUserIds.clear();
        for (UUID roleId : createdRoleIds) {
            jdbcTemplate.update("DELETE FROM sys_role WHERE id = ?::uuid", roleId.toString());
        }
        createdRoleIds.clear();
    }

    @Test
    void sensitiveWordEndpoints_enforcePermissionMatrix() throws Exception {
        mockMvc.perform(get("/api/v1/admin/sensitive-words"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(20001));

        mockMvc.perform(get("/api/v1/admin/sensitive-words").header(HttpHeaders.AUTHORIZATION, "Bearer invalid"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(20006));

        UUID normalUserId = registerUser("mod_norm_", "普通用户");
        String normalToken = login(accountOf(normalUserId), "Pass123456");
        mockMvc.perform(get("/api/v1/admin/sensitive-words").header(HttpHeaders.AUTHORIZATION, bearer(normalToken)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(20007));

        UUID limitedRoleId = createRoleWithPermissions("ROLE_WORD_LIMITED_" + suffix(), List.of("admin:access"));
        UUID limitedUserId = registerUser("mod_lim_", "受限运营");
        bindRole(limitedUserId, limitedRoleId);
        String limitedToken = login(accountOf(limitedUserId), "Pass123456");
        mockMvc.perform(get("/api/v1/admin/sensitive-words").header(HttpHeaders.AUTHORIZATION, bearer(limitedToken)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(20003));

        UUID modUserId = registerUser("mod_ok_", "审核员");
        UUID modRoleId =
                jdbcTemplate.queryForObject("SELECT id FROM sys_role WHERE code = 'ROLE_MODERATOR'", UUID.class);
        bindRole(modUserId, modRoleId);
        String modToken = login(accountOf(modUserId), "Pass123456");
        mockMvc.perform(get("/api/v1/admin/sensitive-words").header(HttpHeaders.AUTHORIZATION, bearer(modToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));
    }

    @Test
    void hotReloadCrud_blocksPostAndRegisterImmediatelyAndUnblocksWhenDisabledOrDeleted() throws Exception {
        String adminToken = login("admin", "Admin123456");
        UUID authorId = registerUser("mod_pub_", "创作者");
        String authorToken = login(accountOf(authorId), "Pass123456");

        String uniqueWord = "ForbiddenTerm_" + suffix();
        String normalizedWord = uniqueWord.toLowerCase();

        // 1. 新增敏感词并触发 Redis 版本号热更新
        MvcResult created = mockMvc.perform(post("/api/v1/admin/sensitive-words")
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "word",
                                "  " + uniqueWord + "  ",
                                "level",
                                "HIGH",
                                "category",
                                "illegal",
                                "enabled",
                                true))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.word").value(normalizedWord))
                .andExpect(jsonPath("$.data.level").value("HIGH"))
                .andExpect(jsonPath("$.data.category").value("ILLEGAL"))
                .andExpect(jsonPath("$.data.enabled").value(true))
                .andReturn();
        UUID wordId = UUID.fromString(jsonText(created, "/data/wordId"));
        createdWordIds.add(wordId);
        assertNotNull(stringRedisTemplate.opsForValue().get(SensitiveWordEngine.VERSION_KEY));

        // 重复新增返回 400 + 70101
        mockMvc.perform(post("/api/v1/admin/sensitive-words")
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("word", normalizedWord, "level", "NORMAL"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(70101));

        // 列表筛选查询可精确命中
        mockMvc.perform(get("/api/v1/admin/sensitive-words")
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken))
                        .param("keyword", normalizedWord)
                        .param("level", "HIGH")
                        .param("enabled", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].wordId").value(wordId.toString()));

        // 在线检测接口立即命中
        mockMvc.perform(post("/api/v1/admin/sensitive-words/check")
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("text", "测试包含 " + uniqueWord + " 文本"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.hit").value(true))
                .andExpect(jsonPath("$.data.highestLevel").value("HIGH"))
                .andExpect(jsonPath("$.data.matches[0].word").value(normalizedWord));

        // 2. 前台发帖（正文与标签）及注册昵称立即被 DFA 拦截返回 400 + 30004
        mockMvc.perform(post("/api/v1/posts")
                        .header(HttpHeaders.AUTHORIZATION, bearer(authorToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "title", "正常标题",
                                "content", "正文夹带 " + uniqueWord + " 被拦截",
                                "visibility", "PUBLIC"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(30004))
                .andExpect(jsonPath("$.message", containsString(normalizedWord)));

        mockMvc.perform(post("/api/v1/posts")
                        .header(HttpHeaders.AUTHORIZATION, bearer(authorToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "title", "正常标题",
                                "content", "正常正文",
                                "visibility", "PUBLIC",
                                "tagNames", List.of("#" + uniqueWord)))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(30004));

        String regName = "nick_" + suffix();
        mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "username",
                                regName,
                                "email",
                                regName + "@landfall.dev",
                                "password",
                                "Pass123456",
                                "nickname",
                                "昵称含" + uniqueWord))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(30004));

        // 3. 停用该敏感词后热更新立即放行
        mockMvc.perform(put("/api/v1/admin/sensitive-words/{wordId}", wordId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "word", normalizedWord, "level", "NORMAL", "category", "SPAM", "enabled", false))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.enabled").value(false))
                .andExpect(jsonPath("$.data.level").value("NORMAL"));

        MvcResult postCreated = mockMvc.perform(post("/api/v1/posts")
                        .header(HttpHeaders.AUTHORIZATION, bearer(authorToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "title", "放行标题",
                                "content", "停用词条后 " + uniqueWord + " 放行",
                                "visibility", "PUBLIC"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andReturn();
        createdPostIds.add(UUID.fromString(jsonText(postCreated, "/data/postId")));

        // 4. 删除敏感词（及删除不存在 ID 返回 404 + 70102）
        mockMvc.perform(delete("/api/v1/admin/sensitive-words/{wordId}", wordId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));

        assertEquals(
                0,
                jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM sensitive_words WHERE id = ?::uuid", Integer.class, wordId.toString()));

        mockMvc.perform(delete("/api/v1/admin/sensitive-words/{wordId}", wordId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(70102));
    }

    @Test
    void crud_survivesRedisVersionKeyLossAndRejectsOverlongUnicodeValues() throws Exception {
        String adminToken = login("admin", "Admin123456");

        // 1. 正常建词后版本号存在
        String firstWord = "版本词_" + suffix();
        MvcResult created = mockMvc.perform(post("/api/v1/admin/sensitive-words")
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                Map.of("word", firstWord, "level", "NORMAL", "category", "GENERAL"))))
                .andExpect(status().isOk())
                .andReturn();
        UUID firstWordId = UUID.fromString(jsonText(created, "/data/wordId"));
        createdWordIds.add(firstWordId);
        String versionBefore = stringRedisTemplate.opsForValue().get(SensitiveWordEngine.VERSION_KEY);
        assertNotNull(versionBefore);

        // 2. Redis 版本键被删（模拟重启丢数据）后增删改词仍单调递增刷新，不撞旧版本号
        stringRedisTemplate.delete(SensitiveWordEngine.VERSION_KEY);
        String secondWord = "丢键后新词_" + suffix();
        MvcResult recreated = mockMvc.perform(post("/api/v1/admin/sensitive-words")
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                Map.of("word", secondWord, "level", "HIGH", "category", "GENERAL"))))
                .andExpect(status().isOk())
                .andReturn();
        UUID secondWordId = UUID.fromString(jsonText(recreated, "/data/wordId"));
        createdWordIds.add(secondWordId);

        String versionAfter = stringRedisTemplate.opsForValue().get(SensitiveWordEngine.VERSION_KEY);
        assertNotNull(versionAfter);
        assertTrue(Long.parseLong(versionAfter) > Long.parseLong(versionBefore), "丢键后重建的版本号必须严格大于历史版本");

        // 新词热更新立即生效
        mockMvc.perform(post("/api/v1/admin/sensitive-words/check")
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("text", "正文夹带 " + secondWord))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.hit").value(true));

        // 删除新词同样走单调自增
        mockMvc.perform(delete("/api/v1/admin/sensitive-words/{wordId}", secondWordId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken)))
                .andExpect(status().isOk());
        createdWordIds.remove(secondWordId);

        // 3. Unicode 归一化膨胀超长：土耳其带点大写 İ 转小写后码点数翻倍，64 个字扩到 128
        mockMvc.perform(post("/api/v1/admin/sensitive-words")
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                Map.of("word", "İ".repeat(64), "level", "NORMAL", "category", "GENERAL"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(10400));

        // 分类归一化膨胀超长：咝音字母 ß 转大写后翻倍，32 个字扩到 64
        mockMvc.perform(post("/api/v1/admin/sensitive-words")
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                Map.of("word", "短词_" + suffix(), "level", "NORMAL", "category", "ß".repeat(32)))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(10400));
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

    private UUID registerUser(String usernamePrefix, String nickname) throws Exception {
        String username = usernamePrefix + suffix();
        String email = username + "@landfall.dev";
        MvcResult result = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "username", username,
                                "email", email,
                                "password", "Pass123456",
                                "nickname", nickname))))
                .andExpect(status().isOk())
                .andReturn();
        UUID userId = UUID.fromString(jsonText(result, "/data/userId"));
        createdUserIds.add(userId);
        return userId;
    }

    private String login(String account, String password) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("account", account, "password", password))))
                .andExpect(status().isOk())
                .andReturn();
        return jsonText(result, "/data/token");
    }

    private String accountOf(UUID userId) {
        return jdbcTemplate.queryForObject("SELECT username FROM sys_user WHERE id = ?", String.class, userId);
    }

    private String jsonText(MvcResult result, String pointer) throws Exception {
        return objectMapper
                .readTree(result.getResponse().getContentAsString())
                .at(pointer)
                .asText();
    }

    private static String bearer(String token) {
        return "Bearer " + token;
    }

    private static String suffix() {
        return UuidV7Generator.generate().toString().replace("-", "").substring(24);
    }
}
