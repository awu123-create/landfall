package com.landfall.module.stat.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.landfall.common.activity.ActivityLogQuery;
import com.landfall.common.activity.UserActivityCount;
import com.landfall.module.auth.UserDirectory;
import com.landfall.module.auth.UserRegistrationMetrics;
import com.landfall.module.auth.UserSummary;
import com.landfall.module.post.PostStatMetrics;
import com.landfall.module.post.TagPostCount;
import com.landfall.module.post.TopRatedPostMetric;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

class StatQueryServiceTest {

    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");

    @Test
    void overview_usesAsiaShanghaiWindowZeroFillsSevenDaysAndUsesPublishedPostMetric() {
        // 2026-12-01T16:30:00Z 对应 Asia/Shanghai 2026-12-02 00:30:00，验证不误按 UTC 归日。
        Clock fixedClock = Clock.fixed(Instant.parse("2026-12-01T16:30:00Z"), ZoneId.of("UTC"));

        UserRegistrationMetrics registrationMetrics = new UserRegistrationMetrics(
                () -> 42L,
                (from, to, zone) -> Map.of(
                        LocalDate.of(2026, 11, 26), 3L,
                        LocalDate.of(2026, 12, 2), 5L));

        UUID dauPastUser = UUID.fromString("01960000-0000-7000-8000-000000000011");
        UUID dauTodayActiveA = UUID.fromString("01960000-0000-7000-8000-000000000012");
        UUID dauTodayActiveB = UUID.fromString("01960000-0000-7000-8000-000000000013");
        UUID dauTodaySoftDeleted = UUID.fromString("01960000-0000-7000-8000-000000000014");

        ActivityLogQuery activityLogQuery = mock(ActivityLogQuery.class);
        when(activityLogQuery.findDailyActiveUserIds(any(), any(), any()))
                .thenReturn(Map.of(
                        LocalDate.of(2026, 11, 28), List.of(dauPastUser),
                        LocalDate.of(2026, 12, 2), List.of(dauTodayActiveA, dauTodaySoftDeleted, dauTodayActiveB)));
        when(activityLogQuery.findTopActiveUsers(any(), any(), anyInt(), anyInt()))
                .thenReturn(List.of());

        UserDirectory userDirectory = new UserDirectory(ids -> {
            Map<UUID, UserSummary> active = new HashMap<>();
            for (UUID id : ids) {
                if (!id.equals(dauTodaySoftDeleted)) {
                    active.put(id, new UserSummary(id, "用户", null, ""));
                }
            }
            return active;
        });

        UUID tagId = UUID.fromString("01960000-0000-7000-8000-000000000001");
        UUID postId = UUID.fromString("01960000-0000-7000-8000-000000000002");
        PostStatMetrics postStatMetrics = new PostStatMetrics(
                () -> 15L,
                ignored -> List.of(new TagPostCount(tagId, "摄影", 9L)),
                () -> Map.of("TEXT", 6L, "IMAGE", 9L),
                ignored ->
                        List.of(new TopRatedPostMetric(postId, "星夜灯塔", "观星者", "IMAGE", new BigDecimal("4.85"), 12, 30)),
                (from, to, zone) -> Map.of(
                        LocalDate.of(2026, 11, 26), 2L,
                        LocalDate.of(2026, 12, 2), 4L));

        StatOverviewResp overview = new StatQueryService(
                        registrationMetrics,
                        activityLogQuery,
                        postStatMetrics,
                        userDirectory,
                        fixedClock,
                        recordingTemplate())
                .overview();

        assertEquals(42L, overview.totalUsers());
        assertEquals(5L, overview.todayNewUsers());
        assertEquals(2L, overview.todayDau());
        // 统计基准日按 Asia/Shanghai 归日为 2026-12-02，而非 UTC 的 2026-12-01。
        assertEquals(LocalDate.of(2026, 12, 2), overview.asOfDate());
        // 7 日窗口精确覆盖 11-26..12-02，缺失日补 0；DAU 已经 UserDirectory 过滤软删账号。
        assertEquals(
                List.of(
                        new DailyStatResp(LocalDate.of(2026, 11, 26), 3L, 0L, 2L),
                        new DailyStatResp(LocalDate.of(2026, 11, 27), 0L, 0L, 0L),
                        new DailyStatResp(LocalDate.of(2026, 11, 28), 0L, 1L, 0L),
                        new DailyStatResp(LocalDate.of(2026, 11, 29), 0L, 0L, 0L),
                        new DailyStatResp(LocalDate.of(2026, 11, 30), 0L, 0L, 0L),
                        new DailyStatResp(LocalDate.of(2026, 12, 1), 0L, 0L, 0L),
                        new DailyStatResp(LocalDate.of(2026, 12, 2), 5L, 2L, 4L)),
                overview.dailyTrends());
        assertEquals(overview.todayDau(), overview.dailyTrends().getLast().dau());

        assertEquals(15L, overview.totalPosts());
        assertEquals(List.of(new TagStatResp(tagId, "摄影", 9L)), overview.topTags());
        assertEquals(
                List.of(
                        new ContentTypeStatResp("TEXT", 6L),
                        new ContentTypeStatResp("IMAGE", 9L),
                        new ContentTypeStatResp("VIDEO", 0L)),
                overview.contentTypeDistribution());
        assertEquals(
                List.of(new TopRatedPostStatResp(postId, "星夜灯塔", "观星者", "IMAGE", new BigDecimal("4.85"), 12, 30)),
                overview.topRatedPosts());
        assertEquals(List.of(), overview.activeUsers());
    }

    @Test
    void overview_activeUsers_batchResolvesNicknamesOnceFiltersSoftDeletedAndCapsAtEight() {
        Clock fixedClock = Clock.fixed(Instant.parse("2026-12-02T04:00:00Z"), SHANGHAI);
        UserRegistrationMetrics registrationMetrics =
                new UserRegistrationMetrics(() -> 0L, (from, to, zone) -> Map.of());
        PostStatMetrics postStatMetrics = new PostStatMetrics(
                () -> 0L, ignored -> List.of(), Map::of, ignored -> List.of(), (from, to, zone) -> Map.of());

        // 11 名候选：前 2 名（排名最高）已软删，不在 UserDirectory 中；其后 9 名有效，Top 8 必须截断第 9 名。
        List<UserActivityCount> candidates = new ArrayList<>();
        Map<UUID, UserSummary> directory = new HashMap<>();
        List<UUID> expectedActiveOrder = new ArrayList<>();
        for (int i = 0; i < 11; i++) {
            UUID userId = UUID.fromString(String.format("01960000-0000-7000-8000-%012d", i + 1));
            candidates.add(new UserActivityCount(userId, 100L - i));
            if (i >= 2) {
                directory.put(userId, new UserSummary(userId, "用户" + i, null, ""));
                expectedActiveOrder.add(userId);
            }
        }

        ActivityLogQuery activityLogQuery = mock(ActivityLogQuery.class);
        when(activityLogQuery.findDailyActiveUserIds(any(), any(), any())).thenReturn(Map.of());
        when(activityLogQuery.findTopActiveUsers(any(), any(), anyInt(), anyInt()))
                .thenReturn(candidates);

        AtomicInteger lookupCalls = new AtomicInteger();
        UserDirectory userDirectory = new UserDirectory((Collection<UUID> ids) -> {
            lookupCalls.incrementAndGet();
            Map<UUID, UserSummary> found = new HashMap<>();
            for (UUID id : ids) {
                if (directory.containsKey(id)) {
                    found.put(id, directory.get(id));
                }
            }
            return found;
        });

        StatOverviewResp overview = new StatQueryService(
                        registrationMetrics,
                        activityLogQuery,
                        postStatMetrics,
                        userDirectory,
                        fixedClock,
                        recordingTemplate())
                .overview();

        assertEquals(1, lookupCalls.get(), "昵称必须经 UserDirectory 一次批量查出，不允许逐个循环单查");
        assertEquals(
                StatQueryService.TOP_ACTIVE_USERS_LIMIT, overview.activeUsers().size());
        List<ActiveUserStatResp> expected = new ArrayList<>();
        for (int i = 2; i < 10; i++) {
            expected.add(new ActiveUserStatResp(expectedActiveOrder.get(i - 2), "用户" + i, 100L - i));
        }
        assertEquals(expected, overview.activeUsers());
    }

    @Test
    void overview_activeUsers_readsNextBatchWhenFirstBatchAllSoftDeleted() {
        Clock fixedClock = Clock.fixed(Instant.parse("2026-12-02T04:00:00Z"), SHANGHAI);
        UserRegistrationMetrics registrationMetrics =
                new UserRegistrationMetrics(() -> 0L, (from, to, zone) -> Map.of());
        PostStatMetrics postStatMetrics = new PostStatMetrics(
                () -> 0L, ignored -> List.of(), Map::of, ignored -> List.of(), (from, to, zone) -> Map.of());

        List<UserActivityCount> firstBatch = new ArrayList<>();
        for (int i = 0; i < StatQueryService.TOP_ACTIVE_USERS_BATCH_SIZE; i++) {
            UUID userId = UUID.fromString(String.format("01960000-0000-7000-8001-%012d", i + 1));
            firstBatch.add(new UserActivityCount(userId, 1000L - i));
        }
        List<UserActivityCount> secondBatch = new ArrayList<>();
        Map<UUID, UserSummary> activeDirectory = new HashMap<>();
        for (int i = 0; i < 10; i++) {
            UUID userId = UUID.fromString(String.format("01960000-0000-7000-8002-%012d", i + 1));
            long count = 300L - i;
            secondBatch.add(new UserActivityCount(userId, count));
            activeDirectory.put(userId, new UserSummary(userId, "有效用户" + i, null, ""));
        }

        ActivityLogQuery activityLogQuery = mock(ActivityLogQuery.class);
        when(activityLogQuery.findDailyActiveUserIds(any(), any(), any())).thenReturn(Map.of());
        when(activityLogQuery.findTopActiveUsers(any(), any(), anyInt(), anyInt()))
                .thenAnswer(invocation -> {
                    int offset = invocation.getArgument(3);
                    if (offset == 0) {
                        return firstBatch;
                    }
                    if (offset == StatQueryService.TOP_ACTIVE_USERS_BATCH_SIZE) {
                        return secondBatch;
                    }
                    return List.of();
                });
        UserDirectory userDirectory = new UserDirectory(ids -> {
            Map<UUID, UserSummary> found = new HashMap<>();
            for (UUID id : ids) {
                if (activeDirectory.containsKey(id)) {
                    found.put(id, activeDirectory.get(id));
                }
            }
            return found;
        });

        StatOverviewResp overview = new StatQueryService(
                        registrationMetrics,
                        activityLogQuery,
                        postStatMetrics,
                        userDirectory,
                        fixedClock,
                        recordingTemplate())
                .overview();

        assertEquals(
                StatQueryService.TOP_ACTIVE_USERS_LIMIT, overview.activeUsers().size());
        for (int i = 0; i < StatQueryService.TOP_ACTIVE_USERS_LIMIT; i++) {
            UserActivityCount candidate = secondBatch.get(i);
            assertEquals(
                    new ActiveUserStatResp(candidate.userId(), "有效用户" + i, candidate.actionCount()),
                    overview.activeUsers().get(i));
        }
        verify(activityLogQuery, times(1)).findTopActiveUsers(any(), any(), eq(32), eq(0));
        verify(activityLogQuery, times(1)).findTopActiveUsers(any(), any(), eq(32), eq(32));
    }

    @Test
    void overview_emptyData_returnsZerosZeroFilledDaysAndCanonicalZeroContentTypes() {
        Clock fixedClock = Clock.fixed(Instant.parse("2026-12-02T04:00:00Z"), SHANGHAI);
        UserRegistrationMetrics registrationMetrics =
                new UserRegistrationMetrics(() -> 0L, (from, to, zone) -> Map.of());
        ActivityLogQuery activityLogQuery = mock(ActivityLogQuery.class);
        when(activityLogQuery.findDailyActiveUserIds(any(), any(), any())).thenReturn(Map.of());
        when(activityLogQuery.findTopActiveUsers(any(), any(), anyInt(), anyInt()))
                .thenReturn(List.of());
        PostStatMetrics postStatMetrics = new PostStatMetrics(
                () -> 0L, ignored -> List.of(), Map::of, ignored -> List.of(), (from, to, zone) -> Map.of());
        AtomicInteger lookupCalls = new AtomicInteger();
        UserDirectory userDirectory = new UserDirectory(ids -> {
            lookupCalls.incrementAndGet();
            return Map.of();
        });

        StatOverviewResp overview = new StatQueryService(
                        registrationMetrics,
                        activityLogQuery,
                        postStatMetrics,
                        userDirectory,
                        fixedClock,
                        recordingTemplate())
                .overview();

        assertEquals(0L, overview.totalUsers());
        assertEquals(0L, overview.todayNewUsers());
        assertEquals(0L, overview.todayDau());
        assertEquals(0L, overview.totalPosts());
        assertEquals(LocalDate.of(2026, 12, 2), overview.asOfDate());
        assertEquals(7, overview.dailyTrends().size());
        assertEquals(
                LocalDate.of(2026, 11, 26), overview.dailyTrends().getFirst().date());
        assertEquals(LocalDate.of(2026, 12, 2), overview.dailyTrends().getLast().date());
        overview.dailyTrends().forEach(point -> {
            assertEquals(0L, point.newUsers());
            assertEquals(0L, point.dau());
            assertEquals(0L, point.postCount());
        });
        assertEquals(List.of(), overview.topTags());
        assertEquals(
                List.of(
                        new ContentTypeStatResp("TEXT", 0L),
                        new ContentTypeStatResp("IMAGE", 0L),
                        new ContentTypeStatResp("VIDEO", 0L)),
                overview.contentTypeDistribution());
        assertEquals(List.of(), overview.topRatedPosts());
        assertEquals(List.of(), overview.activeUsers());
        assertEquals(0, lookupCalls.get(), "无候选活跃用户时不应触发 UserDirectory 查询");
    }

    @Test
    void overview_runsInSingleReadOnlyRepeatableReadTransaction() {
        Clock fixedClock = Clock.fixed(Instant.parse("2026-12-02T04:00:00Z"), SHANGHAI);
        UserRegistrationMetrics registrationMetrics =
                new UserRegistrationMetrics(() -> 0L, (from, to, zone) -> Map.of());
        ActivityLogQuery activityLogQuery = mock(ActivityLogQuery.class);
        when(activityLogQuery.findDailyActiveUserIds(any(), any(), any())).thenReturn(Map.of());
        when(activityLogQuery.findTopActiveUsers(any(), any(), anyInt(), anyInt()))
                .thenReturn(List.of());
        PostStatMetrics postStatMetrics = new PostStatMetrics(
                () -> 0L, ignored -> List.of(), Map::of, ignored -> List.of(), (from, to, zone) -> Map.of());
        RecordingTransactionManager manager = new RecordingTransactionManager();

        new StatQueryService(
                        registrationMetrics,
                        activityLogQuery,
                        postStatMetrics,
                        new UserDirectory(ids -> Map.of()),
                        fixedClock,
                        new TransactionTemplate(manager))
                .overview();

        assertEquals(1, manager.definitions.size(), "看板聚合必须只开启一个快照事务");
        assertEquals(1, manager.commits, "快照事务必须正常提交");
        assertEquals(0, manager.rollbacks, "看板聚合不应回滚");
        TransactionDefinition definition = manager.definitions.get(0);
        assertTrue(definition.isReadOnly(), "看板事务必须是只读");
        assertEquals(
                TransactionDefinition.ISOLATION_REPEATABLE_READ,
                definition.getIsolationLevel(),
                "看板事务必须是 REPEATABLE_READ 快照");
    }

    /** 单元测试用的记录型事务管理器：模板照常包裹回调，但不触碰真实数据库连接，并记录事务定义与提交次数。 */
    private static TransactionTemplate recordingTemplate() {
        return new TransactionTemplate(new RecordingTransactionManager());
    }

    private static final class RecordingTransactionManager implements PlatformTransactionManager {

        private final List<TransactionDefinition> definitions = new ArrayList<>();
        private int commits;
        private int rollbacks;

        @Override
        public TransactionStatus getTransaction(TransactionDefinition definition) {
            definitions.add(definition);
            return new SimpleTransactionStatus();
        }

        @Override
        public void commit(TransactionStatus status) {
            commits++;
        }

        @Override
        public void rollback(TransactionStatus status) {
            rollbacks++;
        }
    }
}
