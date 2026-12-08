package com.landfall.module.auth.internal;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.landfall.common.id.UuidV7Generator;
import com.landfall.support.AbstractIntegrationTest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

abstract class AdminAuthITSupport extends AbstractIntegrationTest {

    static final String ADMIN_PASSWORD = "Admin123456";
    static final String MEMBER_PASSWORD = "Pass123456";

    protected final MockMvc mockMvc;
    protected final ObjectMapper objectMapper;
    protected final JdbcTemplate jdbcTemplate;
    protected final List<UUID> createdUserIds = new ArrayList<>();
    protected final List<UUID> createdRoleIds = new ArrayList<>();

    AdminAuthITSupport(MockMvc mockMvc, ObjectMapper objectMapper, JdbcTemplate jdbcTemplate) {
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

    protected ResultActions call(String token, MockHttpServletRequestBuilder req, Object body) throws Exception {
        req.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        if (body != null) {
            req.contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body));
        }
        return mockMvc.perform(req);
    }

    protected JsonNode okData(String token, MockHttpServletRequestBuilder req, Object body) throws Exception {
        MvcResult result = call(token, req, body)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).path("data");
    }

    protected UUID registerUser(String username) throws Exception {
        return registerUser(username, username + "@landfall.dev", null);
    }

    protected UUID registerUser(String username, String nickname) throws Exception {
        return registerUser(username, username + "@landfall.dev", nickname);
    }

    protected UUID registerUser(String username, String email, String nickname) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("username", username);
        body.put("email", email);
        body.put("password", MEMBER_PASSWORD);
        if (nickname != null) {
            body.put("nickname", nickname);
        }
        MvcResult result = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn();
        UUID userId = UUID.fromString(objectMapper
                .readTree(result.getResponse().getContentAsString())
                .at("/data/userId")
                .asText());
        createdUserIds.add(userId);
        return userId;
    }

    protected String login(String account, String password) throws Exception {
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

    protected String login(UUID userId) throws Exception {
        return login(userId, MEMBER_PASSWORD);
    }

    protected String login(UUID userId, String password) throws Exception {
        return login(usernameOf(userId), password);
    }

    protected void bindRole(UUID userId, UUID roleId) {
        jdbcTemplate.update(
                "INSERT INTO sys_user_role (id, user_id, role_id) VALUES (?, ?, ?)",
                UuidV7Generator.generate(),
                userId,
                roleId);
    }

    protected void bindRolePermission(UUID roleId, UUID permissionId) {
        jdbcTemplate.update(
                "INSERT INTO sys_role_permission (id, role_id, permission_id) VALUES (?, ?, ?)",
                UuidV7Generator.generate(),
                roleId,
                permissionId);
    }

    protected UUID insertRole(String code, Map<String, UUID> permIds, String... permissionCodes) {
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
        return roleId;
    }

    protected UUID insertRole(String code, String... permissionCodes) {
        Map<String, UUID> permIds = permissionCodes.length == 0 ? Map.of() : loadPermissionIdsByCode();
        return insertRole(code, permIds, permissionCodes);
    }

    protected Map<String, UUID> loadPermissionIdsByCode() {
        Map<String, UUID> map = new HashMap<>();
        jdbcTemplate.query("SELECT id, code FROM sys_permission", rs -> {
            map.put(rs.getString("code"), rs.getObject("id", UUID.class));
        });
        return map;
    }

    protected UUID roleIdByCode(String code) {
        return jdbcTemplate.queryForObject("SELECT id FROM sys_role WHERE code = ?", UUID.class, code);
    }

    protected String usernameOf(UUID userId) {
        return jdbcTemplate.queryForObject("SELECT username FROM sys_user WHERE id = ?", String.class, userId);
    }

    protected static String suffix() {
        return UuidV7Generator.generate().toString().replace("-", "").substring(24);
    }
}
