package com.landfall.module.auth.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
 * RBAC 权限快照版本号回归：管理员撤权推进 {@code rbac_version} 后，在途旧请求把旧版本快照晚写回 Redis
 * 也不会复活已撤销的权限，下一次 HTTP 请求立即返回 403。
 */
@AutoConfigureMockMvc
class AuthRbacCacheVersionIT extends AbstractIntegrationTest {

    private static final String MEMBER_INPUT = "Pass123456";

    private final MockMvc mockMvc;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbcTemplate;
    private final List<UUID> createdUserIds = new ArrayList<>();

    @Autowired
    AuthRbacCacheVersionIT(MockMvc mockMvc, ObjectMapper objectMapper, JdbcTemplate jdbcTemplate) {
        this.mockMvc = mockMvc;
        this.objectMapper = objectMapper;
        this.jdbcTemplate = jdbcTemplate;
    }

    @AfterEach
    void cleanupCreatedUsers() {
        for (UUID userId : createdUserIds) {
            jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", userId);
        }
        createdUserIds.clear();
    }

    @Test
    void staleSnapshotWriteBackAfterRevocation_isRejectedByVersionCheck() throws Exception {
        UUID userId = registerUser("rbac_v_");
        bindModeratorRole(userId);
        String token = login(accountOf(userId), MEMBER_INPUT);
        String cacheKey = AuthRbacCache.KEY_PREFIX + userId;

        // 首次请求缓存 v1 权限快照（ROLE_MODERATOR 含 admin:stat:view）并验证可访问
        getAuth("/api/v1/admin/stats/overview", token).andExpect(status().isOk());
        String staleSnapshot = stringRedisTemplate.opsForValue().get(cacheKey);
        long versionBeforeRevoke =
                jdbcTemplate.queryForObject("SELECT rbac_version FROM sys_user WHERE id = ?", Long.class, userId);

        // 管理员撤权：清空角色，同事务推进 rbac_version 并清除缓存
        String adminToken = login("admin", "Admin123456");
        mockMvc.perform(put("/api/v1/admin/users/" + userId + "/roles")
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("roleIds", List.of()))))
                .andExpect(status().isOk());
        long versionAfterRevoke =
                jdbcTemplate.queryForObject("SELECT rbac_version FROM sys_user WHERE id = ?", Long.class, userId);
        assertEquals(versionBeforeRevoke + 1, versionAfterRevoke);

        // 模拟持旧版本的在途请求晚写回撤权前的权限快照
        stringRedisTemplate.opsForValue().set(cacheKey, staleSnapshot);

        // 版本号校验拒绝旧快照：下一次请求立即 403，不命中旧权限
        getAuth("/api/v1/admin/stats/overview", token)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(20007));
    }

    private void bindModeratorRole(UUID userId) {
        UUID moderatorRoleId =
                jdbcTemplate.queryForObject("SELECT id FROM sys_role WHERE code = 'ROLE_MODERATOR'", UUID.class);
        jdbcTemplate.update(
                "INSERT INTO sys_user_role (id, user_id, role_id) VALUES (?, ?, ?)",
                UuidV7Generator.generate(),
                userId,
                moderatorRoleId);
    }

    private UUID registerUser(String usernamePrefix) throws Exception {
        String username = usernamePrefix + suffix();
        MvcResult result = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "username", username, "email", username + "@landfall.dev", "password", MEMBER_INPUT))))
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

    private ResultActions getAuth(String uri, String token) throws Exception {
        return mockMvc.perform(get(uri).header(HttpHeaders.AUTHORIZATION, bearer(token)));
    }

    private static String bearer(String token) {
        return "Bearer " + token;
    }

    private static String suffix() {
        return UuidV7Generator.generate().toString().replace("-", "").substring(24);
    }
}
