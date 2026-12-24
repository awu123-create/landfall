package com.landfall.module.auth.internal.admin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.landfall.module.auth.UserSoftDeletedEvent;
import com.landfall.module.auth.internal.authorization.AuthRbacCache;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.PayloadApplicationEvent;
import org.springframework.context.event.GenericApplicationListener;
import org.springframework.context.support.AbstractApplicationContext;
import org.springframework.core.ResolvableType;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@AutoConfigureMockMvc
class AdminUserIT extends AdminAuthITSupport {

    @Autowired
    private AbstractApplicationContext applicationContext;

    @Autowired
    AdminUserIT(MockMvc mockMvc, ObjectMapper objectMapper, JdbcTemplate jdbcTemplate) {
        super(mockMvc, objectMapper, jdbcTemplate);
    }

    @Test
    void adminUserEndpoints_blockGuestNormalUserAndModerator() throws Exception {
        String s = suffix();
        String normalToken = login(registerUser("guard_norm_" + s));
        UUID moderatorUserId = registerUser("guard_mod_" + s);
        bindRole(moderatorUserId, roleIdByCode("ROLE_MODERATOR"));
        String moderatorToken = login(moderatorUserId);

        for (MockHttpServletRequestBuilder req : allEndpointCalls()) {
            mockMvc.perform(req)
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value(20001));
        }
        for (MockHttpServletRequestBuilder req : allEndpointCalls()) {
            call(normalToken, req, null)
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value(20007));
        }
        for (MockHttpServletRequestBuilder req : allEndpointCalls()) {
            call(moderatorToken, req, null)
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value(20003));
        }
    }

    @Test
    void listUsers_matchesKeywordCaseInsensitivelyAndEscapesWildcards() throws Exception {
        String adminToken = login("admin", ADMIN_PASSWORD);
        String s = suffix();
        registerUser("lst_alice_" + s, "lst_nick_" + s);
        registerUser("lst_w_ld_" + s);
        registerUser("lst_wild_" + s);
        UUID pctUserId = registerUser("lst_pct_" + s, "p%ct" + s);
        registerUser("lst_pct2_" + s, "pXct" + s);
        UUID slashUserId = registerUser("lst_bs_" + s, "b\\k" + s);
        registerUser("lst_bs2_" + s, "bxk" + s);

        // 三字段（username / email / nickname）大小写不敏感检索
        assertKeywordTotalOne(adminToken, "LST_ALICE_" + s);
        assertKeywordTotalOne(adminToken, "LST_ALICE_" + s + "@LANDFALL.DEV");
        assertKeywordTotalOne(adminToken, "LST_NICK_" + s);

        // %、_ 与 \ 经 ESCAPE '\' 转义后按字面匹配
        assertKeywordTotalOne(adminToken, "W_LD_" + s);
        JsonNode pctItems = listItems(adminToken, listReq("P%CT" + s));
        assertEquals(1, pctItems.size());
        assertEquals(pctUserId, UUID.fromString(pctItems.get(0).get("userId").asText()));
        JsonNode slashItems = listItems(adminToken, listReq("B\\K" + s));
        assertEquals(1, slashItems.size());
        assertEquals(
                slashUserId, UUID.fromString(slashItems.get(0).get("userId").asText()));
    }

    @Test
    void listUsers_filtersStatusExcludesDeletedSortsPaginatesAndBackfillsRoles() throws Exception {
        String adminToken = login("admin", ADMIN_PASSWORD);
        String s = suffix();
        UUID aliceId = registerUser("pg_alice_" + s);
        UUID bannedId = registerUser("pg_ban_" + s);
        UUID deletedId = registerUser("pg_del_" + s);
        String lastUsername = "pg_last_" + s;
        registerUser(lastUsername);
        bindRole(aliceId, roleIdByCode("ROLE_MODERATOR"));
        call(adminToken, delete("/api/v1/admin/users/" + deletedId), null).andExpect(status().isOk());
        call(adminToken, put("/api/v1/admin/users/" + bannedId + "/status"), Map.of("status", "BANNED"))
                .andExpect(status().isOk());

        // 默认列表含封禁用户、排除软删用户；状态过滤精确命中
        JsonNode items = listItems(adminToken, listReq(s));
        List<String> defaultUsernames = usernames(items);
        assertEquals("BANNED", findItem(items, "pg_ban_" + s).get("status").asText());
        assertTrue(defaultUsernames.contains("pg_ban_" + s));
        assertFalse(defaultUsernames.contains("pg_del_" + s));
        JsonNode bannedOnly = listItems(adminToken, listReq(s).param("status", "BANNED"));
        assertEquals(1, bannedOnly.size());
        assertEquals("pg_ban_" + s, bannedOnly.get(0).get("username").asText());
        assertFalse(usernames(listItems(adminToken, listReq(s).param("status", "NORMAL")))
                .contains("pg_ban_" + s));

        // 按 created_at DESC, id DESC 排序；分页两页互不重叠
        assertEquals(lastUsername, items.get(0).get("username").asText());
        assertTrue(defaultUsernames.indexOf(lastUsername) < defaultUsernames.indexOf("pg_alice_" + s));
        JsonNode pageOne =
                listItems(adminToken, listReq(s).param("pageSize", "2").param("page", "1"));
        JsonNode pageTwo =
                listItems(adminToken, listReq(s).param("pageSize", "2").param("page", "2"));
        assertEquals(2, pageOne.size());
        assertEquals(1, pageTwo.size());
        Set<String> pageOneIds = userIdSet(pageOne);
        for (String id : userIdSet(pageTwo)) {
            assertFalse(pageOneIds.contains(id));
        }

        // 嵌套 roles 按 (created_at, id) 稳定回填 roleId / code / name
        JsonNode roles = findItem(items, "pg_alice_" + s).get("roles");
        assertEquals(2, roles.size());
        assertEquals("ROLE_USER", roles.get(0).get("code").asText());
        assertEquals("普通用户", roles.get(0).get("name").asText());
        assertEquals(
                roleIdByCode("ROLE_USER").toString(), roles.get(0).get("roleId").asText());
        assertEquals("ROLE_MODERATOR", roles.get(1).get("code").asText());
        assertEquals("内容审核员", roles.get(1).get("name").asText());
        assertEquals(
                roleIdByCode("ROLE_MODERATOR").toString(),
                roles.get(1).get("roleId").asText());

        // 分页超限静默钳位至 maxSize，page=0 / pageSize=0 显式 400/10400
        call(adminToken, listReq(s).param("pageSize", "500"), null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.pageSize").value(100));
        call(adminToken, listReq(s).param("page", "0"), null)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(10400));
        call(adminToken, listReq(s).param("pageSize", "0"), null)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(10400));
    }

    @Test
    void updateStatus_bansUnbansKicksAllSessionsAndGuardsSelf() throws Exception {
        String s = suffix();
        UUID ephemeralAdminId = createEphemeralSuperAdmin("ban_adm_" + s);
        String adminToken = login(ephemeralAdminId);
        UUID targetId = registerUser("ban_u_" + s);
        String token1 = login(targetId);
        String token2 = login(targetId);
        assertEquals(Boolean.TRUE, stringRedisTemplate.hasKey(AuthRbacCache.KEY_PREFIX + targetId));

        call(adminToken, put("/api/v1/admin/users/" + ephemeralAdminId + "/status"), Map.of("status", "BANNED"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(20105));
        call(adminToken, put("/api/v1/admin/users/" + UUID.randomUUID() + "/status"), Map.of("status", "BANNED"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(50002));

        // 封禁：双端旧 Token 立即 403/20004（封禁标记命中），公开路由静默降级游客，Redis 权限缓存清除，重登 403/20004
        call(adminToken, put("/api/v1/admin/users/" + targetId + "/status"), Map.of("status", "BANNED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));
        assertEquals(Boolean.FALSE, stringRedisTemplate.hasKey(AuthRbacCache.KEY_PREFIX + targetId));
        for (String token : List.of(token1, token2)) {
            call(token, get("/api/v1/auth/me"), null)
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value(20004));
            call(token, get("/api/v1/public/health"), null)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(0));
        }
        loginExpect(usernameOf(targetId), MEMBER_PASSWORD, 403, 20004);

        // 解封：旧 Token 不复活仍 403/20004，重新登录签发新 Token 恢复访问
        call(adminToken, put("/api/v1/admin/users/" + targetId + "/status"), Map.of("status", "NORMAL"))
                .andExpect(status().isOk());
        for (String token : List.of(token1, token2)) {
            call(token, get("/api/v1/auth/me"), null)
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value(20004));
        }
        call(login(targetId), get("/api/v1/auth/me"), null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));
    }

    @Test
    void resetPassword_rotatesCredentialsKicksSessionsAndAllowsSelf() throws Exception {
        String s = suffix();
        UUID ephemeralAdminId = createEphemeralSuperAdmin("rst_adm_" + s);
        String adminToken = login(ephemeralAdminId);
        UUID targetId = registerUser("rst_u_" + s);
        String targetToken = login(targetId);

        call(adminToken, post("/api/v1/admin/users/" + UUID.randomUUID() + "/reset-password"), null)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(50002));

        String tempPassword = okData(adminToken, post("/api/v1/admin/users/" + targetId + "/reset-password"), null)
                .get("temporaryPassword")
                .asText();
        assertStrongTempPassword(tempPassword);

        call(targetToken, get("/api/v1/auth/me"), null)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(20006));
        loginExpect(usernameOf(targetId), MEMBER_PASSWORD, 400, 20103);
        call(login(targetId, tempPassword), get("/api/v1/auth/me"), null).andExpect(status().isOk());

        // 管理员允许对自己重置密码且旧 Token 立即失效（使用独立测试超管，不污染引导 admin）
        String selfTemp = okData(adminToken, post("/api/v1/admin/users/" + ephemeralAdminId + "/reset-password"), null)
                .get("temporaryPassword")
                .asText();
        assertStrongTempPassword(selfTemp);
        call(adminToken, get("/api/v1/auth/me"), null)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(20006));
        assertFalse(login(ephemeralAdminId, selfTemp).isBlank());
    }

    @Test
    void deleteUser_softDeletesKicksSessionsAndAllowsReregistration() throws Exception {
        String s = suffix();
        UUID ephemeralAdminId = createEphemeralSuperAdmin("del_adm_" + s);
        String adminToken = login(ephemeralAdminId);
        String username = "del_u_" + s;
        UUID targetId = registerUser(username);
        String targetToken = login(targetId);

        call(adminToken, delete("/api/v1/admin/users/" + ephemeralAdminId), null)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(20105));
        call(adminToken, delete("/api/v1/admin/users/" + UUID.randomUUID()), null)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(50002));

        call(adminToken, delete("/api/v1/admin/users/" + targetId), null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));
        call(targetToken, get("/api/v1/auth/me"), null)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(20006));
        call(adminToken, delete("/api/v1/admin/users/" + targetId), null)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(50002));
        call(adminToken, listReq(username), null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0));

        // 原用户名与邮箱（含大小写变体）软删后可重新注册，获得全新 UUID 并可登录
        UUID newUserId = registerUser(username.toUpperCase(), (username + "@landfall.dev").toUpperCase(), null);
        assertNotEquals(targetId, newUserId);
        call(login(newUserId), get("/api/v1/auth/me"), null).andExpect(status().isOk());
    }

    @Test
    void replaceRoles_validatesDedupesAndKeepsOldBindingsOnReject() throws Exception {
        String adminToken = login("admin", ADMIN_PASSWORD);
        UUID targetId = registerUser("rl_u_" + suffix());
        UUID userRoleId = roleIdByCode("ROLE_USER");
        UUID moderatorRoleId = roleIdByCode("ROLE_MODERATOR");

        Map<String, Object> nullListBody = new HashMap<>();
        nullListBody.put("roleIds", null);
        call(adminToken, replaceRolesReq(targetId), nullListBody)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(10400));
        call(adminToken, replaceRolesReq(targetId), Map.of("roleIds", Arrays.asList(null, userRoleId)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(10400));

        call(adminToken, replaceRolesReq(targetId), Map.of("roleIds", List.of(UUID.randomUUID())))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(70002));
        assertEquals(List.of("ROLE_USER"), roleCodesOf(targetId));

        // 重复 roleId 去重：[user, mod, user] 落库仅两条绑定
        call(adminToken, replaceRolesReq(targetId), Map.of("roleIds", List.of(userRoleId, moderatorRoleId, userRoleId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));
        assertEquals(2, roleCodesOf(targetId).size());
        assertEquals(Set.of("ROLE_USER", "ROLE_MODERATOR"), new HashSet<>(roleCodesOf(targetId)));

        // 普通用户允许空数组清空全部角色
        call(adminToken, replaceRolesReq(targetId), Map.of("roleIds", List.of()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));
        assertEquals(List.of(), roleCodesOf(targetId));
    }

    @Test
    void superAdminProtection_blocksSubAdminEscalationAcrossAllWriteEndpointsAndGuardsSelfLockout() throws Exception {
        String s = suffix();
        UUID ephemeralAdminId = createEphemeralSuperAdmin("prot_adm_" + s);
        String adminToken = login(ephemeralAdminId);
        UUID adminRoleId = roleIdByCode("ROLE_ADMIN");
        UUID userRoleId = roleIdByCode("ROLE_USER");
        UUID moderatorRoleId = roleIdByCode("ROLE_MODERATOR");

        // 超管摘除自身 ROLE_ADMIN 命中防自锁 20105，绑定原样保留
        call(adminToken, replaceRolesReq(ephemeralAdminId), Map.of("roleIds", List.of(moderatorRoleId, userRoleId)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(20105));
        assertTrue(roleCodesOf(ephemeralAdminId).contains("ROLE_ADMIN"));

        UUID subRoleId = insertRole("sub_admin_" + s, "admin:access", "admin:user:manage");
        UUID subUserId = registerUser("sub_adm_" + s);
        bindRole(subUserId, subRoleId);
        String subToken = login(subUserId);
        UUID plainUserId = registerUser("sub_tgt_" + s);

        // 非超管子管理员对 ROLE_ADMIN 目标的任何写操作（重置密码/封禁/软删/改角色）一律 403/20003
        call(subToken, post("/api/v1/admin/users/" + ephemeralAdminId + "/reset-password"), null)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(20003));
        call(subToken, put("/api/v1/admin/users/" + ephemeralAdminId + "/status"), Map.of("status", "BANNED"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(20003));
        call(subToken, delete("/api/v1/admin/users/" + ephemeralAdminId), null)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(20003));
        call(subToken, replaceRolesReq(ephemeralAdminId), Map.of("roleIds", List.of(adminRoleId, moderatorRoleId)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(20003));
        call(subToken, replaceRolesReq(ephemeralAdminId), Map.of("roleIds", List.of(moderatorRoleId, userRoleId)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(20003));
        assertTrue(roleCodesOf(ephemeralAdminId).contains("ROLE_ADMIN"));
        call(adminToken, get("/api/v1/auth/me"), null).andExpect(status().isOk());

        // 非超管子管理员给自己或他人授予 ROLE_ADMIN 一律 403/20003
        call(subToken, replaceRolesReq(subUserId), Map.of("roleIds", List.of(userRoleId, adminRoleId)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(20003));
        call(subToken, replaceRolesReq(plainUserId), Map.of("roleIds", List.of(userRoleId, adminRoleId)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(20003));

        // 非超管子管理员允许对自己重置密码，也允许编辑并清空自己的非超管角色
        String subTemp = okData(subToken, post("/api/v1/admin/users/" + subUserId + "/reset-password"), null)
                .get("temporaryPassword")
                .asText();
        assertStrongTempPassword(subTemp);
        String freshSubToken = login(subUserId, subTemp);
        call(freshSubToken, replaceRolesReq(subUserId), Map.of("roleIds", List.of(subRoleId, moderatorRoleId)))
                .andExpect(status().isOk());
        assertEquals(Set.of("sub_admin_" + s, "ROLE_MODERATOR"), new HashSet<>(roleCodesOf(subUserId)));
        call(freshSubToken, replaceRolesReq(subUserId), Map.of("roleIds", List.of()))
                .andExpect(status().isOk());
        assertEquals(List.of(), roleCodesOf(subUserId));
        call(freshSubToken, get("/api/v1/admin/users"), null)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(20007));
    }

    @Test
    void replaceRoles_evictsCacheAndGrantsModeratorStatsImmediately() throws Exception {
        String adminToken = login("admin", ADMIN_PASSWORD);
        UUID targetId = registerUser("st_u_" + suffix());
        String targetToken = login(targetId);
        assertEquals(Boolean.TRUE, stringRedisTemplate.hasKey(AuthRbacCache.KEY_PREFIX + targetId));
        call(targetToken, get("/api/v1/admin/stats/overview"), null)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(20007));

        call(adminToken, replaceRolesReq(targetId), Map.of("roleIds", List.of(roleIdByCode("ROLE_MODERATOR"))))
                .andExpect(status().isOk());

        assertEquals(Boolean.FALSE, stringRedisTemplate.hasKey(AuthRbacCache.KEY_PREFIX + targetId));
        call(targetToken, get("/api/v1/admin/stats/overview"), null).andExpect(status().isOk());
    }

    @Test
    void deleteUser_publishesSoftDeletedEventInsideTransactionAndSkipsWhenUserMissing() throws Exception {
        String adminToken = login("admin", ADMIN_PASSWORD);
        UUID targetId = registerUser("evt_u_" + suffix());

        SoftDeletedEventListener listener = new SoftDeletedEventListener();
        applicationContext.addApplicationListener(listener);
        try {
            call(adminToken, delete("/api/v1/admin/users/" + targetId), null)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(0));

            assertEquals(1, listener.events.size());
            assertEquals(targetId, listener.events.get(0).userId());
            assertTrue(listener.transactionActive.get(0), "软删事件必须与软删 UPDATE 同在活跃事务内发布，回滚时不留悬空事件");

            // 目标已软删：重复删除返 404/50002，不再发布事件
            call(adminToken, delete("/api/v1/admin/users/" + targetId), null)
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value(50002));
            assertEquals(1, listener.events.size());
        } finally {
            applicationContext.removeApplicationListener(listener);
        }
    }

    /** 记录软删事件与事件到达时的事务状态；事件以非 ApplicationEvent 载荷发布，需实现通用监听器接口。 */
    private static final class SoftDeletedEventListener implements GenericApplicationListener {

        private final List<UserSoftDeletedEvent> events = new CopyOnWriteArrayList<>();
        private final List<Boolean> transactionActive = new CopyOnWriteArrayList<>();

        @Override
        public boolean supportsEventType(ResolvableType eventType) {
            return true;
        }

        @Override
        public void onApplicationEvent(ApplicationEvent event) {
            if (event instanceof PayloadApplicationEvent<?> payload
                    && payload.getPayload() instanceof UserSoftDeletedEvent softDeleted) {
                events.add(softDeleted);
                transactionActive.add(TransactionSynchronizationManager.isActualTransactionActive());
            }
        }
    }

    @Test
    void replaceRoles_concurrentDisjointSubmissions_endUpWithOneConsistentSet() throws Exception {
        String adminToken = login("admin", ADMIN_PASSWORD);
        UUID targetId = registerUser("cc_u_" + suffix());
        Set<UUID> setA = Set.of(roleIdByCode("ROLE_USER"));
        Set<UUID> setB = Set.of(roleIdByCode("ROLE_MODERATOR"));

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<Integer>> results = new ArrayList<>();
            for (Set<UUID> roleIds : List.of(setA, setB)) {
                results.add(pool.submit(() -> {
                    start.await();
                    MvcResult result = call(
                                    adminToken, replaceRolesReq(targetId), Map.of("roleIds", List.copyOf(roleIds)))
                            .andReturn();
                    return result.getResponse().getStatus();
                }));
            }
            start.countDown();
            for (Future<Integer> result : results) {
                assertEquals(200, result.get(30, TimeUnit.SECONDS));
            }
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(10, TimeUnit.SECONDS);
        }

        Set<UUID> finalBindings = new HashSet<>(
                jdbcTemplate.queryForList("SELECT role_id FROM sys_user_role WHERE user_id = ?", UUID.class, targetId));
        assertTrue(finalBindings.equals(setA) || finalBindings.equals(setB), "最终绑定必须严格等于两份互不相交集合之一");
    }

    @Test
    void replaceRoles_concurrentMutualSuperAdminDemotion_preservesAtLeastOneSuperAdmin() throws Exception {
        String s = suffix();
        UUID adminA = createEphemeralSuperAdmin("mut_a_" + s);
        UUID adminB = createEphemeralSuperAdmin("mut_b_" + s);
        String tokenA = login(adminA);
        String tokenB = login(adminB);
        UUID userRoleId = roleIdByCode("ROLE_USER");

        ExecutorService pool = Executors.newFixedThreadPool(2);
        List<Integer> statuses = new ArrayList<>();
        try {
            CountDownLatch start = new CountDownLatch(1);
            Future<Integer> f1 = pool.submit(() -> {
                start.await();
                return call(tokenA, replaceRolesReq(adminB), Map.of("roleIds", List.of(userRoleId)))
                        .andReturn()
                        .getResponse()
                        .getStatus();
            });
            Future<Integer> f2 = pool.submit(() -> {
                start.await();
                return call(tokenB, replaceRolesReq(adminA), Map.of("roleIds", List.of(userRoleId)))
                        .andReturn()
                        .getResponse()
                        .getStatus();
            });
            start.countDown();
            statuses.add(f1.get(30, TimeUnit.SECONDS));
            statuses.add(f2.get(30, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(10, TimeUnit.SECONDS);
        }

        assertEquals(Set.of(200, 403), new HashSet<>(statuses), "并发互降只能一方成功、另一方 403 拒绝");
        boolean aStillAdmin = roleCodesOf(adminA).contains("ROLE_ADMIN");
        boolean bStillAdmin = roleCodesOf(adminB).contains("ROLE_ADMIN");
        assertTrue(aStillAdmin ^ bStillAdmin, "两名测试超管最终必有且仅有一人保留 ROLE_ADMIN");
    }

    private UUID createEphemeralSuperAdmin(String username) throws Exception {
        UUID userId = registerUser(username);
        bindRole(userId, roleIdByCode("ROLE_ADMIN"));
        return userId;
    }

    private static MockHttpServletRequestBuilder listReq(String keyword) {
        return get("/api/v1/admin/users").param("keyword", keyword);
    }

    private static MockHttpServletRequestBuilder replaceRolesReq(UUID userId) {
        return put("/api/v1/admin/users/" + userId + "/roles");
    }

    private List<MockHttpServletRequestBuilder> allEndpointCalls() throws Exception {
        UUID probe = UUID.randomUUID();
        return List.of(
                get("/api/v1/admin/users"),
                put("/api/v1/admin/users/" + probe + "/status")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("status", "NORMAL"))),
                post("/api/v1/admin/users/" + probe + "/reset-password"),
                delete("/api/v1/admin/users/" + probe),
                replaceRolesReq(probe)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("roleIds", List.of()))));
    }

    private JsonNode listItems(String adminToken, MockHttpServletRequestBuilder req) throws Exception {
        return okData(adminToken, req, null).path("items");
    }

    private void assertKeywordTotalOne(String adminToken, String keyword) throws Exception {
        call(adminToken, listReq(keyword), null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1));
    }

    private void loginExpect(String account, String password, int httpStatus, int code) throws Exception {
        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("account", account, "password", password))))
                .andExpect(status().is(httpStatus))
                .andExpect(jsonPath("$.code").value(code));
    }

    private List<String> roleCodesOf(UUID userId) {
        return jdbcTemplate.queryForList(
                "SELECT r.code FROM sys_user_role ur JOIN sys_role r ON r.id = ur.role_id"
                        + " WHERE ur.user_id = ? ORDER BY r.created_at, r.id",
                String.class,
                userId);
    }

    private static void assertStrongTempPassword(String password) {
        assertTrue(password.matches("[A-Za-z0-9]{12}"));
        assertTrue(password.chars().anyMatch(Character::isUpperCase));
        assertTrue(password.chars().anyMatch(Character::isLowerCase));
        assertTrue(password.chars().anyMatch(Character::isDigit));
    }

    private static List<String> usernames(JsonNode items) {
        List<String> values = new ArrayList<>();
        items.forEach(node -> values.add(node.get("username").asText()));
        return values;
    }

    private static Set<String> userIdSet(JsonNode items) {
        Set<String> values = new HashSet<>();
        items.forEach(node -> values.add(node.get("userId").asText()));
        return values;
    }

    private static JsonNode findItem(JsonNode items, String username) {
        for (JsonNode item : items) {
            if (username.equals(item.get("username").asText())) {
                return item;
            }
        }
        throw new AssertionError("Expected listed user " + username);
    }
}
