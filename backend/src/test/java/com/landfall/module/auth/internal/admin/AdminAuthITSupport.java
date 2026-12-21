package com.landfall.module.auth.internal.admin;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.landfall.common.id.UuidV7Generator;
import com.landfall.support.AbstractIntegrationTest;
import com.landfall.support.BusinessApiFixture;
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

public abstract class AdminAuthITSupport extends AbstractIntegrationTest {

    protected static final String ADMIN_PASSWORD = "Admin123456";
    protected static final String MEMBER_PASSWORD = "Pass123456";

    protected final MockMvc mockMvc;
    protected final ObjectMapper objectMapper;
    protected final JdbcTemplate jdbcTemplate;
    protected final BusinessApiFixture fixture;
    protected final List<UUID> createdUserIds = new ArrayList<>();
    protected final List<UUID> createdRoleIds = new ArrayList<>();

    protected AdminAuthITSupport(MockMvc mockMvc, ObjectMapper objectMapper, JdbcTemplate jdbcTemplate) {
        this.mockMvc = mockMvc;
        this.objectMapper = objectMapper;
        this.jdbcTemplate = jdbcTemplate;
        this.fixture = new BusinessApiFixture(mockMvc, objectMapper, jdbcTemplate);
    }

    @AfterEach
    protected void cleanupTestRecords() {
        createdUserIds.forEach(id -> jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", id));
        createdUserIds.clear();
        createdRoleIds.forEach(id -> jdbcTemplate.update("DELETE FROM sys_role WHERE id = ?", id));
        createdRoleIds.clear();
        fixture.cleanup();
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
        try {
            List<UUID> roleIds = new ArrayList<>(jdbcTemplate.queryForList(
                    "SELECT role_id FROM sys_user_role WHERE user_id = ?", UUID.class, userId));
            if (!roleIds.contains(roleId)) {
                roleIds.add(roleId);
            }
            fixture.replaceUserRoles(userId, roleIds);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to bind role via admin API", ex);
        }
    }

    protected void bindRolePermission(UUID roleId, UUID permissionId) {
        try {
            String permissionCode = jdbcTemplate.queryForObject(
                    "SELECT code FROM sys_permission WHERE id = ?", String.class, permissionId);
            List<String> codes = new ArrayList<>(jdbcTemplate.queryForList(
                    """
                    SELECT p.code
                      FROM sys_role_permission rp
                      JOIN sys_permission p ON p.id = rp.permission_id
                     WHERE rp.role_id = ?
                    """,
                    String.class,
                    roleId));
            if (!codes.contains(permissionCode)) {
                codes.add(permissionCode);
            }
            fixture.replaceRolePermissions(roleId, codes);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to replace role permissions via admin API", ex);
        }
    }

    protected UUID insertRole(String code, Map<String, UUID> permIds, String... permissionCodes) {
        try {
            UUID roleId = fixture.createRole(code, List.of(permissionCodes));
            createdRoleIds.add(roleId);
            return roleId;
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to create role via admin API", ex);
        }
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
