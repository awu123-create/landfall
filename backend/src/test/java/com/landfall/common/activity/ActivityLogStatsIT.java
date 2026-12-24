package com.landfall.common.activity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.landfall.common.id.UuidV7Generator;
import com.landfall.support.AbstractIntegrationTest;
import com.landfall.support.BusinessApiFixture;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * 真库验证活跃日志按日去重用户、活跃用户排行查询：窗口边界、Asia/Shanghai 归日、
 * 同用户多行为累加、同票数按 user_id 确定性排序与 limit/offset 截断。
 */
@AutoConfigureMockMvc
class ActivityLogStatsIT extends AbstractIntegrationTest {

    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");

    private final MockMvc mockMvc;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbcTemplate;
    private final ActivityLogQuery activityLogQuery;
    private final BusinessApiFixture fixture;
    private final List<UUID> createdUserIds = new ArrayList<>();

    @Autowired
    ActivityLogStatsIT(
            MockMvc mockMvc,
            ObjectMapper objectMapper,
            JdbcTemplate jdbcTemplate,
            ActivityLogQuery activityLogQuery,
            ActivityLogRecorder activityLogRecorder) {
        this.mockMvc = mockMvc;
        this.objectMapper = objectMapper;
        this.jdbcTemplate = jdbcTemplate;
        this.activityLogQuery = activityLogQuery;
        this.fixture = new BusinessApiFixture(mockMvc, objectMapper, jdbcTemplate, activityLogRecorder);
    }

    @AfterEach
    void cleanupCreatedUsers() {
        // user_activity_logs 经 user_id 外键 ON DELETE CASCADE 随测试用户一并清理
        deleteUsersCascade(jdbcTemplate, createdUserIds);
        createdUserIds.clear();
        fixture.cleanup();
    }

    @Test
    void findDailyActiveUserIds_bucketsShanghaiDaysRespectsBoundariesAndDeduplicatesUsers() throws Exception {
        UUID firstUser = registerUser("act_da_");
        UUID secondUser = registerUser("act_db_");
        // 左闭右开窗口：fromInclusive 即 2031-01-01T15:45:00Z，toExclusive 即 2031-01-02T16:00:00Z
        Instant from = Instant.parse("2031-01-01T15:45:00Z");
        Instant to = Instant.parse("2031-01-02T16:00:00Z");
        // 恰等于 fromInclusive 的行为计入左边界；15:45Z 归上海日 2031-01-01
        insertActivityLog(firstUser, "LOGIN", from);
        // 同一用户同一上海日重复行为只保留一个去重 ID
        insertActivityLog(firstUser, "POST_CREATE", Instant.parse("2031-01-02T02:00:00Z"));
        insertActivityLog(secondUser, "LOGIN", Instant.parse("2031-01-02T03:00:00Z"));
        // 16:30Z 已跨 UTC 零点，上海时间 2031-01-02 00:30，归日为 2031-01-02
        insertActivityLog(firstUser, "LOGIN", Instant.parse("2031-01-01T16:30:00Z"));
        // 恰等于 toExclusive 的记录因右开边界不计入
        insertActivityLog(secondUser, "LOGIN", to);

        Map<LocalDate, List<UUID>> actual = activityLogQuery.findDailyActiveUserIds(from, to, SHANGHAI);

        assertEquals(
                Map.of(
                        LocalDate.of(2031, 1, 1), List.of(firstUser),
                        LocalDate.of(2031, 1, 2), List.of(firstUser, secondUser)),
                actual);
        // 无任何行为的窗口返回空 Map 而非补零日
        assertEquals(
                Map.of(),
                activityLogQuery.findDailyActiveUserIds(
                        Instant.parse("2031-05-01T00:00:00Z"), Instant.parse("2031-05-02T00:00:00Z"), SHANGHAI));
    }

    @Test
    void findDailyActiveUserIds_rejectsInvalidArguments() {
        Instant from = Instant.parse("2031-01-01T00:00:00Z");
        Instant to = Instant.parse("2031-01-02T00:00:00Z");
        assertThrows(NullPointerException.class, () -> activityLogQuery.findDailyActiveUserIds(null, to, SHANGHAI));
        assertThrows(NullPointerException.class, () -> activityLogQuery.findDailyActiveUserIds(from, null, SHANGHAI));
        assertThrows(NullPointerException.class, () -> activityLogQuery.findDailyActiveUserIds(from, to, null));
        assertThrows(IllegalArgumentException.class, () -> activityLogQuery.findDailyActiveUserIds(to, to, SHANGHAI));
        assertThrows(IllegalArgumentException.class, () -> activityLogQuery.findDailyActiveUserIds(to, from, SHANGHAI));
    }

    @Test
    void findTopActiveUsers_accumulatesActionsTiesByUserIdAndTruncatesByLimitAndOffset() throws Exception {
        UUID prolificA = registerUser("act_ta_");
        UUID prolificB = registerUser("act_tb_");
        UUID casual = registerUser("act_tc_");
        UUID outsideWindow = registerUser("act_tz_");
        Instant from = Instant.parse("2031-03-01T00:00:00Z");
        Instant to = Instant.parse("2031-03-02T00:00:00Z");
        // 两名用户各 3 次活跃行为：同票数必须按 user_id ASC 确定性排序
        for (int i = 0; i < 3; i++) {
            insertActivityLog(prolificA, "POST_CREATE", from.plusSeconds(i * 60L));
            insertActivityLog(prolificB, "COMMENT_CREATE", from.plusSeconds(i * 120L));
        }
        insertActivityLog(casual, "POST_LIKE", from.plusSeconds(300L));
        // 恰等于 toExclusive 的记录因右开边界不计入
        insertActivityLog(prolificA, "LOGIN", to);
        // 窗口外的多次活跃行为不参与排行
        for (int i = 0; i < 5; i++) {
            insertActivityLog(
                    outsideWindow,
                    "LOGIN",
                    Instant.parse("2031-04-01T00:00:00Z").plusSeconds(i));
        }

        List<UUID> tiedOrder = List.of(prolificA, prolificB).stream()
                .sorted(Comparator.naturalOrder())
                .toList();

        assertEquals(
                List.of(
                        new UserActivityCount(tiedOrder.get(0), 3L),
                        new UserActivityCount(tiedOrder.get(1), 3L),
                        new UserActivityCount(casual, 1L)),
                activityLogQuery.findTopActiveUsers(from, to, 3, 0));
        // limit 截断：仅保留排行前 N 名
        assertEquals(
                List.of(new UserActivityCount(tiedOrder.get(0), 3L), new UserActivityCount(tiedOrder.get(1), 3L)),
                activityLogQuery.findTopActiveUsers(from, to, 2, 0));
        // offset 稳定分页：跳过前两名后读取第三名
        assertEquals(List.of(new UserActivityCount(casual, 1L)), activityLogQuery.findTopActiveUsers(from, to, 2, 2));
        // 无任何活跃记录的窗口返回空列表
        assertEquals(
                List.of(),
                activityLogQuery.findTopActiveUsers(
                        Instant.parse("2031-06-01T00:00:00Z"), Instant.parse("2031-06-02T00:00:00Z"), 5, 0));
    }

    @Test
    void findTopActiveUsers_rejectsInvalidArguments() {
        Instant from = Instant.parse("2031-03-01T00:00:00Z");
        Instant to = Instant.parse("2031-03-02T00:00:00Z");
        assertThrows(NullPointerException.class, () -> activityLogQuery.findTopActiveUsers(null, to, 2, 0));
        assertThrows(NullPointerException.class, () -> activityLogQuery.findTopActiveUsers(from, null, 2, 0));
        assertThrows(IllegalArgumentException.class, () -> activityLogQuery.findTopActiveUsers(to, to, 2, 0));
        assertThrows(IllegalArgumentException.class, () -> activityLogQuery.findTopActiveUsers(to, from, 2, 0));
        assertThrows(IllegalArgumentException.class, () -> activityLogQuery.findTopActiveUsers(from, to, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> activityLogQuery.findTopActiveUsers(from, to, -1, 0));
        assertThrows(IllegalArgumentException.class, () -> activityLogQuery.findTopActiveUsers(from, to, 2, -1));
    }

    private void insertActivityLog(UUID userId, String actionType, Instant createdAt) {
        fixture.recordActivityAt(userId, ActivityAction.valueOf(actionType), null, createdAt);
    }

    private UUID registerUser(String usernamePrefix) throws Exception {
        String username = usernamePrefix + suffix();
        MvcResult result = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "username", username, "email", username + "@landfall.dev", "password", "Pass123456"))))
                .andExpect(status().isOk())
                .andReturn();
        UUID userId = UUID.fromString(objectMapper
                .readTree(result.getResponse().getContentAsString())
                .at("/data/userId")
                .asText());
        createdUserIds.add(userId);
        return userId;
    }

    private static String suffix() {
        return UuidV7Generator.generate().toString().replace("-", "").substring(24);
    }
}
