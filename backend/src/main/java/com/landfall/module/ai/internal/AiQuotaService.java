package com.landfall.module.ai.internal;

import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

/**
 * 基于 Redis Lua 脚本的 AI 用户每日配额原子限流器（按 {@code Asia/Shanghai} 自然日重置）。
 *
 * <p>发布页 AI 创作助手与详情页正文评论双总结共用每名用户每日限额（默认 30 次），超限抛出 {@code 429 / 60001}。
 */
@Service
class AiQuotaService {

    static final ZoneId QUOTA_ZONE = ZoneId.of("Asia/Shanghai");
    private static final String USER_KEY_PREFIX = "landfall:ai:quota:user:";
    private static final long KEY_TTL_SECONDS = Duration.ofHours(48).toSeconds();

    private static final DefaultRedisScript<Long> RESERVE_SCRIPT = new DefaultRedisScript<>(
            """
            local current = tonumber(redis.call('GET', KEYS[1]) or '0')
            local limit = tonumber(ARGV[1])
            if current >= limit then
                return -1
            end
            local next = redis.call('INCR', KEYS[1])
            if next == 1 then
                redis.call('EXPIRE', KEYS[1], tonumber(ARGV[2]))
            end
            return limit - next
            """,
            Long.class);

    private static final DefaultRedisScript<Long> REFUND_SCRIPT = new DefaultRedisScript<>(
            """
            local current = tonumber(redis.call('GET', KEYS[1]) or '0')
            if current > 0 then
                redis.call('DECR', KEYS[1])
                return 1
            end
            return 0
            """,
            Long.class);

    private final StringRedisTemplate stringRedisTemplate;
    private final AiProperties aiProperties;
    private final Clock defaultClock;
    private volatile Clock clock;
    private volatile Integer dailyLimitOverrideForTest;

    @Autowired
    AiQuotaService(StringRedisTemplate stringRedisTemplate, AiProperties aiProperties) {
        this(stringRedisTemplate, aiProperties, Clock.system(QUOTA_ZONE));
    }

    AiQuotaService(StringRedisTemplate stringRedisTemplate, AiProperties aiProperties, Clock clock) {
        this.stringRedisTemplate = Objects.requireNonNull(stringRedisTemplate, "stringRedisTemplate must not be null");
        this.aiProperties = Objects.requireNonNull(aiProperties, "aiProperties must not be null");
        this.defaultClock = Objects.requireNonNull(clock, "clock must not be null");
        this.clock = clock;
    }

    QuotaReservation reserveUserQuota(UUID userId) {
        Objects.requireNonNull(userId, "userId must not be null");
        String redisKey = userKey(userId);
        int limit = dailyUserLimit();
        Long remaining = stringRedisTemplate.execute(
                RESERVE_SCRIPT, List.of(redisKey), Integer.toString(limit), Long.toString(KEY_TTL_SECONDS));
        if (remaining == null || remaining < 0L) {
            throw new BusinessException(ErrorCode.AI_QUOTA_EXCEEDED);
        }
        return new QuotaReservation(redisKey, remaining.intValue());
    }

    void refundUserQuota(QuotaReservation reservation) {
        Objects.requireNonNull(reservation, "reservation must not be null");
        stringRedisTemplate.execute(REFUND_SCRIPT, List.of(reservation.redisKey()));
    }

    int dailyUserLimit() {
        Integer override = dailyLimitOverrideForTest;
        return override != null ? override : aiProperties.dailyUserLimit();
    }

    void overrideDailyLimitForTest(Integer dailyLimit) {
        this.dailyLimitOverrideForTest = dailyLimit;
    }

    void overrideClockForTest(Clock overrideClock) {
        this.clock = Objects.requireNonNull(overrideClock, "overrideClock must not be null");
    }

    void resetForTest() {
        this.dailyLimitOverrideForTest = null;
        this.clock = defaultClock;
    }

    private String userKey(UUID userId) {
        LocalDate today = LocalDate.now(clock.withZone(QUOTA_ZONE));
        return USER_KEY_PREFIX + today + ":" + userId;
    }

    record QuotaReservation(String redisKey, int remaining) {

        QuotaReservation {
            Objects.requireNonNull(redisKey, "redisKey must not be null");
        }
    }
}
