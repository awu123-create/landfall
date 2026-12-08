package com.landfall.module.auth.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.landfall.common.id.UuidV7Generator;
import com.landfall.support.AbstractIntegrationTest;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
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
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@AutoConfigureMockMvc
class AdminRbacIT extends AbstractIntegrationTest {

    private static final String ADMIN_PASSWORD = "Admin123456";
    private static final String MEMBER_PASSWORD = "Pass123456";
    private static final List<String> ADMIN_PERMISSION_CODES = List.of(
            "admin:access",
            "admin:user:manage",
            "admin:role:manage",
            "admin:post:manage",
            "admin:comment:manage",
            "admin:tag:manage",
            "admin:audit:review",
            "admin:word:manage",
            "admin:stat:view");
    private static final List<String> MODERATOR_PERMISSION_CODES = List.of(
            "admin:access",
            "admin:post:manage",
            "admin:comment:manage",
            "admin:tag:manage",
            "admin:audit:review",
            "admin:word:manage",
            "admin:stat:view");

    private final MockMvc mockMvc;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbcTemplate;
    private final List<UUID> createdUserIds = new ArrayList<>();
    private final List<UUID> createdRoleIds = new ArrayList<>();

    @Autowired
    AdminRbacIT(MockMvc mockMvc, ObjectMapper objectMapper, JdbcTemplate jdbcTemplate) {
        this.mockMvc = mockMvc;
        this.objectMapper = objectMapper;
        this.jdbcTemplate = jdbcTemplate;
    }

    @AfterEach
    void cleanupTestRecords() {
        createdUserIds.forEach(id -> jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", id));
        createdUserIds.clear();
        createdRoleIds.forEach(id -> jdbcTemplate.update("DELETE FROM sys_role WHERE id = ?", id));
        createdRoleIds.clear();
    }

    @Test
    void rbacEndpoints_blockGuestNormalUserAndModeratorWithoutRoleManage() throws Exception {
        String s = suffix();
        registerUser("rbac_norm_" + s);
        String normalToken = login("rbac_norm_" + s, MEMBER_PASSWORD);
        UUID moderatorUserId = registerUser("rbac_mod_" + s);
        bindRole(moderatorUserId, roleIdByCode("ROLE_MODERATOR"));
        String moderatorToken = login("rbac_mod_" + s, MEMBER_PASSWORD);

        for (MockHttpServletRequestBuilder req : allEndpointCalls(s)) {
            mockMvc.perform(req)
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value(20001));
        }
        for (MockHttpServletRequestBuilder req : allEndpointCalls(s)) {
            call(normalToken, req, null)
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value(20007));
        }
        for (MockHttpServletRequestBuilder req : allEndpointCalls(s)) {
            call(moderatorToken, req, null)
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value(20003));
        }
    }

    @Test
    void permissionTreeAndRoleList_returnOrderedSeedTreeAndAlignedPermissions() throws Exception {
        String adminToken = login("admin", ADMIN_PASSWORD);
        Map<String, UUID> permIds = loadPermissionIdsByCode();

        JsonNode tree = okData(adminToken, get("/api/v1/admin/permissions/tree"), null);
        assertEquals(1, tree.size());
        JsonNode root = tree.get(0);
        assertEquals("admin:access", root.get("code").asText());
        assertEquals(10, root.get("sortOrder").asInt());
        List<String> childCodes = new ArrayList<>();
        for (JsonNode child : root.get("children")) {
            childCodes.add(child.get("code").asText());
            assertTrue(child.get("children").isEmpty());
        }
        assertEquals(ADMIN_PERMISSION_CODES.subList(1, 9), childCodes);

        String emptyCode = "rbac_empty_" + suffix();
        String scrambledCode = "rbac_scrambled_" + suffix();
        insertRole(emptyCode);
        insertRole(scrambledCode, permIds, "admin:stat:view", "admin:access", "admin:post:manage");

        JsonNode roles = okData(adminToken, get("/api/v1/admin/roles"), null);
        assertEquals(5, roles.size());
        assertRole(roles.get(0), "ROLE_USER", true, List.of(), permIds);
        assertRole(roles.get(1), "ROLE_MODERATOR", true, MODERATOR_PERMISSION_CODES, permIds);
        assertRole(roles.get(2), "ROLE_ADMIN", true, ADMIN_PERMISSION_CODES, permIds);
        assertRole(roles.get(3), emptyCode, false, List.of(), permIds);
        assertRole(
                roles.get(4),
                scrambledCode,
                false,
                List.of("admin:access", "admin:post:manage", "admin:stat:view"),
                permIds);
    }

    @Test
    void roleCrud_validatesNormalizesProtectsBuiltinsAndEvictsCacheOnDelete() throws Exception {
        String adminToken = login("admin", ADMIN_PASSWORD);
        String s = suffix();

        // Create: trim + default description + duplicate 70003 + invalid 10400
        JsonNode created = createTrackedRole(adminToken, " cr_" + s + " ", "  自定义角色  ", null);
        UUID roleId = UUID.fromString(created.get("roleId").asText());
        assertEquals("cr_" + s, created.get("code").asText());
        assertEquals("自定义角色", created.get("name").asText());
        assertEquals("", created.get("description").asText());
        assertFalse(created.get("builtin").asBoolean());
        assertTrue(created.get("permissionIds").isEmpty());
        assertFalse(created.get("createdAt").isNull());

        call(adminToken, post("/api/v1/admin/roles"), Map.of("code", "cr_" + s, "name", "重名"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(70003));
        for (Map<String, Object> invalid : List.of(
                Map.<String, Object>of("code", "   ", "name", "名称"),
                Map.<String, Object>of("code", "cr_b_" + s, "name", "   "),
                Map.<String, Object>of("code", "cr_l_" + s, "name", "超长", "description", "x".repeat(256)))) {
            call(adminToken, post("/api/v1/admin/roles"), invalid)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value(10400));
        }

        // Update: keeps code and existing permissions, refreshes updatedAt; missing -> 70002
        bindRolePermission(roleId, loadPermissionIdsByCode().get("admin:access"));
        Instant backdated = backdateUpdatedAt(roleId);
        JsonNode updated = okData(
                adminToken, put("/api/v1/admin/roles/" + roleId), Map.of("name", "  新名  ", "description", "新描述"));
        assertEquals("cr_" + s, updated.get("code").asText());
        assertEquals("新名", updated.get("name").asText());
        assertEquals("新描述", updated.get("description").asText());
        assertTrue(Instant.parse(updated.get("updatedAt").asText()).isAfter(backdated));
        assertEquals(List.of("admin:access"), toTextList(updated.get("permissionCodes")));
        call(adminToken, put("/api/v1/admin/roles/" + UUID.randomUUID()), Map.of("name", "任意"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(70002));

        // Delete: builtin 70001, missing 70002, custom role evicts bound user cache immediately
        call(adminToken, delete("/api/v1/admin/roles/" + roleIdByCode("ROLE_USER")), null)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(70001));
        call(adminToken, delete("/api/v1/admin/roles/" + UUID.randomUUID()), null)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(70002));

        UUID userId = registerUser("del_u_" + s);
        bindRole(userId, roleId);
        String userToken = login("del_u_" + s, MEMBER_PASSWORD);
        assertEquals(Boolean.TRUE, stringRedisTemplate.hasKey(AuthRbacCache.KEY_PREFIX + userId));
        assertTrue(toTextList(okData(userToken, get("/api/v1/auth/me"), null).path("roles"))
                .contains("cr_" + s));

        call(adminToken, delete("/api/v1/admin/roles/" + roleId), null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));
        assertEquals(Boolean.FALSE, stringRedisTemplate.hasKey(AuthRbacCache.KEY_PREFIX + userId));
        assertFalse(toTextList(okData(userToken, get("/api/v1/auth/me"), null).path("roles"))
                .contains("cr_" + s));
    }

    @Test
    void replaceRolePermissions_enforcesRulesAtomicallyAndNormalizesBindings() throws Exception {
        String adminToken = login("admin", ADMIN_PASSWORD);
        Map<String, UUID> permIds = loadPermissionIdsByCode();
        UUID roleId = UUID.fromString(createTrackedRole(adminToken, "rp_" + suffix(), "权限角色", null)
                .get("roleId")
                .asText());
        UUID adminRoleId = roleIdByCode("ROLE_ADMIN");
        bindRolePermission(roleId, permIds.get("admin:access"));

        Map<String, Object> nullListBody = new HashMap<>();
        nullListBody.put("permissionIds", null);
        call(adminToken, put("/api/v1/admin/roles/" + roleId + "/permissions"), nullListBody)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(10400));
        call(
                        adminToken,
                        put("/api/v1/admin/roles/" + roleId + "/permissions"),
                        Map.of("permissionIds", Arrays.asList(permIds.get("admin:access"), null)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(10400));
        call(
                        adminToken,
                        put("/api/v1/admin/roles/" + roleId + "/permissions"),
                        Map.of("permissionIds", List.of(UUID.randomUUID())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(70004));
        for (String requiredCode : List.of("admin:access", "admin:role:manage")) {
            List<UUID> missingCore = ADMIN_PERMISSION_CODES.stream()
                    .filter(code -> !code.equals(requiredCode))
                    .map(permIds::get)
                    .toList();
            call(
                            adminToken,
                            put("/api/v1/admin/roles/" + adminRoleId + "/permissions"),
                            Map.of("permissionIds", missingCore))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value(70005));
        }
        call(
                        adminToken,
                        put("/api/v1/admin/roles/" + UUID.randomUUID() + "/permissions"),
                        Map.of("permissionIds", List.of(permIds.get("admin:access"))))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(70002));

        // 全部拒绝后原有绑定完好无损
        JsonNode rolesAfterReject = okData(adminToken, get("/api/v1/admin/roles"), null);
        assertRole(rolesAfterReject.get(2), "ROLE_ADMIN", true, ADMIN_PERMISSION_CODES, permIds);
        assertEquals(List.of("admin:access"), toTextList(rolesAfterReject.get(3).get("permissionCodes")));

        // 去重、按 (sortOrder, id) 排序、刷新 updatedAt、支持空数组清空
        Instant backdated = backdateUpdatedAt(roleId);
        JsonNode replaced = okData(
                adminToken,
                put("/api/v1/admin/roles/" + roleId + "/permissions"),
                Map.of(
                        "permissionIds",
                        List.of(
                                permIds.get("admin:stat:view"),
                                permIds.get("admin:post:manage"),
                                permIds.get("admin:stat:view"))));
        assertEquals(List.of("admin:post:manage", "admin:stat:view"), toTextList(replaced.get("permissionCodes")));
        assertTrue(Instant.parse(replaced.get("updatedAt").asText()).isAfter(backdated));

        JsonNode cleared = okData(
                adminToken, put("/api/v1/admin/roles/" + roleId + "/permissions"), Map.of("permissionIds", List.of()));
        assertTrue(cleared.get("permissionIds").isEmpty());
        assertTrue(cleared.get("permissionCodes").isEmpty());
    }

    @Test
    void replaceRolePermissions_evictsOnlyBoundUsersCacheAndRevokesModeratorStatsImmediately() throws Exception {
        String adminToken = login("admin", ADMIN_PASSWORD);
        Map<String, UUID> permIds = loadPermissionIdsByCode();
        String s = suffix();
        UUID modRoleId = roleIdByCode("ROLE_MODERATOR");
        Instant originalModUpdatedAt = jdbcTemplate
                .queryForObject("SELECT updated_at FROM sys_role WHERE id = ?", OffsetDateTime.class, modRoleId)
                .toInstant();

        UUID modUser1 = registerUser("ev_m1_" + s);
        UUID modUser2 = registerUser("ev_m2_" + s);
        UUID unrelatedUser = registerUser("ev_u3_" + s);
        bindRole(modUser1, modRoleId);
        bindRole(modUser2, modRoleId);
        String modToken1 = login("ev_m1_" + s, MEMBER_PASSWORD);
        login("ev_m2_" + s, MEMBER_PASSWORD);
        login("ev_u3_" + s, MEMBER_PASSWORD);
        assertEquals(Boolean.TRUE, stringRedisTemplate.hasKey(AuthRbacCache.KEY_PREFIX + modUser1));
        assertEquals(Boolean.TRUE, stringRedisTemplate.hasKey(AuthRbacCache.KEY_PREFIX + modUser2));
        assertEquals(Boolean.TRUE, stringRedisTemplate.hasKey(AuthRbacCache.KEY_PREFIX + unrelatedUser));

        try {
            call(modToken1, get("/api/v1/admin/stats/overview"), null)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(0));

            List<UUID> withoutStatView = MODERATOR_PERMISSION_CODES.stream()
                    .filter(code -> !code.equals("admin:stat:view"))
                    .map(permIds::get)
                    .toList();
            JsonNode updated = okData(
                    adminToken,
                    put("/api/v1/admin/roles/" + modRoleId + "/permissions"),
                    Map.of("permissionIds", withoutStatView));
            assertEquals(6, updated.get("permissionIds").size());

            // 仅绑定 ROLE_MODERATOR 的两位用户缓存被清除，无关用户缓存保留
            assertEquals(Boolean.FALSE, stringRedisTemplate.hasKey(AuthRbacCache.KEY_PREFIX + modUser1));
            assertEquals(Boolean.FALSE, stringRedisTemplate.hasKey(AuthRbacCache.KEY_PREFIX + modUser2));
            assertEquals(Boolean.TRUE, stringRedisTemplate.hasKey(AuthRbacCache.KEY_PREFIX + unrelatedUser));

            // 已登录审核员使用原令牌下一次请求立刻 403/20003
            call(modToken1, get("/api/v1/admin/stats/overview"), null)
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value(20003));
        } finally {
            jdbcTemplate.update("DELETE FROM sys_role_permission WHERE role_id = ?", modRoleId);
            for (String code : MODERATOR_PERMISSION_CODES) {
                bindRolePermission(modRoleId, permIds.get(code));
            }
            jdbcTemplate.update(
                    "UPDATE sys_role SET updated_at = ? WHERE id = ?",
                    OffsetDateTime.ofInstant(originalModUpdatedAt, ZoneOffset.UTC),
                    modRoleId);
        }
    }

    private ResultActions call(String token, MockHttpServletRequestBuilder req, Object body) throws Exception {
        req.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        if (body != null) {
            req.contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body));
        }
        return mockMvc.perform(req);
    }

    private JsonNode okData(String token, MockHttpServletRequestBuilder req, Object body) throws Exception {
        MvcResult result = call(token, req, body)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).path("data");
    }

    private JsonNode createTrackedRole(String adminToken, String code, String name, String description)
            throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("code", code);
        body.put("name", name);
        if (description != null) {
            body.put("description", description);
        }
        JsonNode created = okData(adminToken, post("/api/v1/admin/roles"), body);
        createdRoleIds.add(UUID.fromString(created.get("roleId").asText()));
        return created;
    }

    private Instant backdateUpdatedAt(UUID roleId) {
        Instant backdated = Instant.parse("2020-01-01T00:00:00Z");
        jdbcTemplate.update(
                "UPDATE sys_role SET updated_at = ? WHERE id = ?",
                OffsetDateTime.ofInstant(backdated, ZoneOffset.UTC),
                roleId);
        return backdated;
    }

    private List<MockHttpServletRequestBuilder> allEndpointCalls(String s) throws Exception {
        UUID roleId = UUID.randomUUID();
        String code = "rbac_probe_" + s;
        return List.of(
                get("/api/v1/admin/permissions/tree"),
                get("/api/v1/admin/roles"),
                post("/api/v1/admin/roles")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("code", code, "name", code))),
                put("/api/v1/admin/roles/" + roleId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("name", code))),
                delete("/api/v1/admin/roles/" + roleId),
                put("/api/v1/admin/roles/" + roleId + "/permissions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("permissionIds", List.of()))));
    }

    private void assertRole(
            JsonNode role, String code, boolean builtin, List<String> expectedCodes, Map<String, UUID> permIds) {
        assertEquals(code, role.get("code").asText());
        assertEquals(builtin, role.get("builtin").asBoolean());
        assertEquals(expectedCodes, toTextList(role.get("permissionCodes")));
        assertEquals(
                expectedCodes.stream().map(c -> permIds.get(c).toString()).toList(),
                toTextList(role.get("permissionIds")));
        assertFalse(role.get("roleId").isNull());
        assertFalse(role.get("createdAt").isNull());
        assertFalse(role.get("updatedAt").isNull());
    }

    private Map<String, UUID> loadPermissionIdsByCode() {
        Map<String, UUID> map = new HashMap<>();
        jdbcTemplate.query("SELECT id, code FROM sys_permission", rs -> {
            map.put(rs.getString("code"), rs.getObject("id", UUID.class));
        });
        return map;
    }

    private UUID roleIdByCode(String code) {
        return jdbcTemplate.queryForObject("SELECT id FROM sys_role WHERE code = ?", UUID.class, code);
    }

    private UUID registerUser(String username) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "username",
                                username,
                                "email",
                                username + "@landfall.dev",
                                "password",
                                MEMBER_PASSWORD))))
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

    private void bindRole(UUID userId, UUID roleId) {
        jdbcTemplate.update(
                "INSERT INTO sys_user_role (id, user_id, role_id) VALUES (?, ?, ?)",
                UuidV7Generator.generate(),
                userId,
                roleId);
    }

    private void bindRolePermission(UUID roleId, UUID permissionId) {
        jdbcTemplate.update(
                "INSERT INTO sys_role_permission (id, role_id, permission_id) VALUES (?, ?, ?)",
                UuidV7Generator.generate(),
                roleId,
                permissionId);
    }

    private void insertRole(String code, Map<String, UUID> permIds, String... permissionCodes) {
        UUID roleId = UuidV7Generator.generate();
        jdbcTemplate.update(
                "INSERT INTO sys_role (id, code, name, description, is_builtin) VALUES (?, ?, ?, '', false)",
                roleId,
                code,
                code);
        createdRoleIds.add(roleId);
        for (String permCode : permissionCodes) {
            bindRolePermission(roleId, permIds.get(permCode));
        }
    }

    private void insertRole(String code) {
        insertRole(code, Map.of());
    }

    private static List<String> toTextList(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.forEach(node -> values.add(node.asText()));
        return values;
    }

    private static String suffix() {
        return UuidV7Generator.generate().toString().replace("-", "").substring(24);
    }
}
