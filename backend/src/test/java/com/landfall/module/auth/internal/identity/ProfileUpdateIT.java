package com.landfall.module.auth.internal.identity;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.common.id.UuidV7Generator;
import com.landfall.module.auth.AuthenticatedUser;
import com.landfall.support.AbstractIntegrationTest;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 个人资料编辑真库集成测试：昵称/简介生效、空白昵称拒绝、敏感词拦截，以及资料定向更新与改密 CAS 并发安全。
 */
@AutoConfigureMockMvc
class ProfileUpdateIT extends AbstractIntegrationTest {

    private static final String INITIAL_INPUT = "Pass123456";

    private final MockMvc mockMvc;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbcTemplate;
    private final IdentityService authService;
    private final TransactionTemplate transactionTemplate;
    private final List<UUID> createdUserIds = new ArrayList<>();
    private final List<String> createdWords = new ArrayList<>();

    @Autowired
    ProfileUpdateIT(
            MockMvc mockMvc,
            ObjectMapper objectMapper,
            JdbcTemplate jdbcTemplate,
            IdentityService authService,
            TransactionTemplate transactionTemplate) {
        this.mockMvc = mockMvc;
        this.objectMapper = objectMapper;
        this.jdbcTemplate = jdbcTemplate;
        this.authService = authService;
        this.transactionTemplate = transactionTemplate;
    }

    @AfterEach
    void cleanupCreatedUsers() {
        for (UUID userId : createdUserIds) {
            jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", userId);
        }
        createdUserIds.clear();
        for (String word : createdWords) {
            jdbcTemplate.update("DELETE FROM sensitive_words WHERE word = ?", word);
        }
        createdWords.clear();
    }

    @Test
    void updatesNicknameAndBioAndReflectsInMeAndPublicProfile() throws Exception {
        UUID userId = registerUser("profile_a_");
        String token = login(accountOf(userId));

        mockMvc.perform(put("/api/v1/auth/profile")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("nickname", "新的昵称", "bio", "新的简介：喜欢城市漫游"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.nickname").value("新的昵称"))
                .andExpect(jsonPath("$.data.bio").value("新的简介：喜欢城市漫游"));

        mockMvc.perform(get("/api/v1/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.nickname").value("新的昵称"));

        mockMvc.perform(get("/api/v1/public/users/{userId}/profile", userId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.nickname").value("新的昵称"))
                .andExpect(jsonPath("$.data.bio").value("新的简介：喜欢城市漫游"));
    }

    @Test
    void rejectsBlankNickname() throws Exception {
        UUID userId = registerUser("profile_b_");
        String token = login(accountOf(userId));

        mockMvc.perform(put("/api/v1/auth/profile")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("nickname", "  ", "bio", ""))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void rejectsNicknameContainingSensitiveWord() throws Exception {
        String sensitiveWord = "违禁测试词" + suffix();
        createSensitiveWord(sensitiveWord);

        UUID userId = registerUser("profile_c_");
        String token = login(accountOf(userId));

        mockMvc.perform(put("/api/v1/auth/profile")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                Map.of("nickname", "前缀" + sensitiveWord, "bio", "正常简介"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(30004));
    }

    @Test
    void updateProfile_doesNotOverwriteConcurrentBanAndRotatedHash() throws Exception {
        UUID userId = registerUser("profile_race_");
        String username = usernameOf(userId);
        CountDownLatch lockHeld = new CountDownLatch(1);
        CountDownLatch releaseBan = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            // 事务 1 先持行锁将账号改为 BANNED 并轮换哈希但暂不提交；
            // 若 updateProfile 退回旧版「先读旧 MVCC 快照(NORMAL)再整行 updateById」，等锁释放后就会把封禁与新哈希覆盖回旧值。
            Future<?> banTx = pool.submit(() -> transactionTemplate.executeWithoutResult(status -> {
                jdbcTemplate.update(
                        "UPDATE sys_user SET status = 'BANNED', password_hash = ? WHERE id = ?",
                        "rotated-hash",
                        userId);
                lockHeld.countDown();
                try {
                    assertTrue(releaseBan.await(30, TimeUnit.SECONDS));
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            }));
            assertTrue(lockHeld.await(30, TimeUnit.SECONDS));

            Future<?> profileTx = pool.submit(() -> authService.updateProfile(
                    new AuthenticatedUser(userId, username, Set.of("ROLE_USER"), Set.of()),
                    new UpdateProfileReq("并发昵称", "并发简介")));

            await().atMost(10, TimeUnit.SECONDS).until(() -> {
                Integer waiting = jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM pg_stat_activity"
                                + " WHERE datname = current_database() AND wait_event_type = 'Lock'",
                        Integer.class);
                return waiting != null && waiting > 0;
            });

            releaseBan.countDown();
            banTx.get(30, TimeUnit.SECONDS);
            profileTx.get(30, TimeUnit.SECONDS);
        } finally {
            releaseBan.countDown();
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
        }

        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT nickname, bio, status, password_hash, updated_at FROM sys_user WHERE id = ?", userId);
        assertEquals("并发昵称", row.get("nickname"));
        assertEquals("并发简介", row.get("bio"));
        assertEquals("BANNED", row.get("status"));
        assertEquals("rotated-hash", row.get("password_hash"));
    }

    @Test
    void changePassword_concurrentSubmissionsWithSameOldPassword_casAllowsExactlyOneWinner() throws Exception {
        UUID userId = registerUser("pwd_cas_");
        String candidateA = "NewPassCas1";
        String candidateB = "NewPassCas2";
        CyclicBarrier barrier = new CyclicBarrier(2);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        List<ErrorCode> failures = new ArrayList<>();
        String winnerValue;
        try {
            List<Future<Boolean>> submissions = new ArrayList<>();
            for (String candidate : List.of(candidateA, candidateB)) {
                submissions.add(pool.submit(() -> {
                    barrier.await(30, TimeUnit.SECONDS);
                    try {
                        authService.changePassword(userId, new ChangePasswordReq(INITIAL_INPUT, candidate));
                        return true;
                    } catch (BusinessException ex) {
                        failures.add(ex.getErrorCode());
                        return false;
                    }
                }));
            }
            long winners = 0;
            String winner = null;
            for (int i = 0; i < submissions.size(); i++) {
                if (submissions.get(i).get(30, TimeUnit.SECONDS)) {
                    winners++;
                    winner = i == 0 ? candidateA : candidateB;
                }
            }
            assertEquals(1, winners, "并发改密必须严格一个成功");
            assertEquals(ErrorCode.INVALID_OLD_PASSWORD, failures.get(0));
            winnerValue = winner;
        } finally {
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
        }

        // 库中哈希严格等于胜者的新密码，败者密码不能登录
        loginExpect(usernameOf(userId), winnerValue, 200);
        loginExpect(usernameOf(userId), winnerValue.equals(candidateA) ? candidateB : candidateA, 400);
    }

    private void createSensitiveWord(String word) throws Exception {
        createdWords.add(word);
        String adminToken = adminToken();
        mockMvc.perform(post("/api/v1/admin/sensitive-words")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                Map.of("word", word, "level", "HIGH", "category", "GENERAL"))))
                .andExpect(status().isOk());
    }

    private String adminToken() throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(
                                objectMapper.writeValueAsString(Map.of("account", "admin", "password", "Admin123456"))))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper
                .readTree(result.getResponse().getContentAsString())
                .at("/data/token")
                .asText();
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

    private String login(String account) throws Exception {
        return loginExpect(account, "Pass123456", 200);
    }

    private String loginExpect(String account, String password, int expectedStatus) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("account", account, "password", password))))
                .andExpect(status().is(expectedStatus))
                .andReturn();
        return objectMapper
                .readTree(result.getResponse().getContentAsString())
                .at("/data/token")
                .asText();
    }

    private String accountOf(UUID userId) {
        return jdbcTemplate.queryForObject("SELECT username FROM sys_user WHERE id = ?", String.class, userId);
    }

    private String usernameOf(UUID userId) {
        return accountOf(userId);
    }

    private static String suffix() {
        return UuidV7Generator.generate().toString().replace("-", "").substring(24);
    }
}
