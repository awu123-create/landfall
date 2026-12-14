package com.landfall.module.ai.internal;

import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.module.ai.AiProperties;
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
 * 基于 Redis 原子 Lua 脚本的双配额隔离限流器（按 {@code Asia/Shanghai} 自然日重置）：
 *
 * <ul>
 *   <li>个人每日限额：服务发布页助手与详情页总结，超限抛出 {@code 429 / 60001}；
 *   <li>系统每日限额：仅服务后台异步合规审核，独立隔离，不挤占也不受限于个人配额。
 * </ul>
 */
@Service
class AiQuotaService {

    static final ZoneId QUOTA_ZONE = ZoneId.of("Asia/Shanghai");
    private static final String USER_KEY_PREFIX = "landfall:ai:quota:user:";
    private static final String SYSTEM_KEY_PREFIX = "landfall:ai:quota:system:";
    private static final long KEY_TTL_SECONDS = Duration.ofHours(48).toSeconds();

    private static final DefaultRedisScript<Long> CONSUME_SCRIPT = new DefaultRedisScript<>(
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
            if current <= 0 then
                return 0
            end
            return redis.call('DECR', KEYS[1])
            """,
            Long.class);

    private final StringRedisTemplate stringRedisTemplate;
    private final AiProperties aiProperties;
    private final Clock clock;
    private volatile Integer userLimitOverrideForTest;
    private volatile Integer systemLimitOverrideForTest;

    @Autowired
    AiQuotaService(StringRedisTemplate stringRedisTemplate, AiProperties aiProperties) {
        this(stringRedisTemplate, aiProperties, Clock.system(QUOTA_ZONE));
    }

    AiQuotaService(StringRedisTemplate stringRedisTemplate, AiProperties aiProperties, Clock clock) {
        this.stringRedisTemplate = Objects.requireNonNull(stringRedisTemplate, "stringRedisTemplate must not be null");
        this.aiProperties = Objects.requireNonNull(aiProperties, "aiProperties must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    int consumeUserQuota(UUID userId) {
        Objects.requireNonNull(userId, "userId must not be null");
        int limit = userDailyLimit();
        Long remaining = stringRedisTemplate.execute(
                CONSUME_SCRIPT, List.of(userKey(userId)), Integer.toString(limit), Long.toString(KEY_TTL_SECONDS));
        if (remaining == null || remaining < 0L) {
            throw new BusinessException(ErrorCode.AI_RATE_LIMIT_EXCEEDED);
        }
        return remaining.intValue();
    }

    void refundUserQuota(UUID userId) {
        if (userId == null) {
            return;
        }
        stringRedisTemplate.execute(REFUND_SCRIPT, List.of(userKey(userId)));
    }

    int remainingUserQuota(UUID userId) {
        Objects.requireNonNull(userId, "userId must not be null");
        String raw = stringRedisTemplate.opsForValue().get(userKey(userId));
        int used = parseCount(raw);
        return Math.max(0, userDailyLimit() - used);
    }

    boolean tryConsumeSystemQuota() {
        int limit = systemDailyLimit();
        Long remaining = stringRedisTemplate.execute(
                CONSUME_SCRIPT, List.of(systemKey()), Integer.toString(limit), Long.toString(KEY_TTL_SECONDS));
        return remaining != null && remaining >= 0L;
    }

    int userDailyLimit() {
        Integer override = userLimitOverrideForTest;
        return override != null ? override : aiProperties.userDailyLimit();
    }

    int systemDailyLimit() {
        Integer override = systemLimitOverrideForTest;
        return override != null ? override : aiProperties.systemDailyLimit();
    }

    LocalDate currentQuotaDate() {
        return LocalDate.now(clock.withZone(QUOTA_ZONE));
    }

    void overrideLimitsForTest(Integer userLimit, Integer systemLimit) {
        this.userLimitOverrideForTest = userLimit;
        this.systemLimitOverrideForTest = systemLimit;
    }

    void resetLimitsForTest() {
        this.userLimitOverrideForTest = null;
        this.systemLimitOverrideForTest = null;
    }

    private String userKey(UUID userId) {
        return USER_KEY_PREFIX + userId + ":" + currentQuotaDate();
    }

    private String systemKey() {
        return SYSTEM_KEY_PREFIX + currentQuotaDate();
    }

    private static int parseCount(String raw) {
        if (raw == null || raw.isBlank()) {
            return 0;
        }
        try {
            return Math.max(0, Integer.parseInt(raw.strip()));
        } catch (NumberFormatException ex) {
            return 0;
        }
    }
}
