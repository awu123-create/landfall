package com.landfall.module.moderation.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.module.moderation.SensitiveWordGuard;
import com.landfall.module.moderation.SensitiveWordLevel;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

class SensitiveWordEngineTest {

    @Test
    @SuppressWarnings("unchecked") // Mockito mock(ValueOperations.class) 返回原始类型，仅测试桩构造。
    void check_cachesCompiledDictionaryAndHotReloadsWhenRedisVersionChanges() {
        SensitiveWordMapper mapper = mock(SensitiveWordMapper.class);
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);

        AtomicReference<String> redisVersion = new AtomicReference<>("1");
        when(valueOps.get(SensitiveWordEngine.VERSION_KEY)).thenAnswer(invocation -> redisVersion.get());
        when(mapper.selectAllEnabled())
                .thenReturn(List.of(SensitiveWordEntity.create("旧词", SensitiveWordLevel.NORMAL, "GENERAL", true)))
                .thenReturn(List.of(SensitiveWordEntity.create("新词", SensitiveWordLevel.HIGH, "ILLEGAL", true)));

        SensitiveWordEngine engine = new SensitiveWordEngine(mapper, redisTemplate);

        assertTrue(engine.check(List.of("包含旧词")).hit());
        // 版本号未变（仍为 1），直接命中内存缓存，不重复查库
        assertFalse(engine.check(List.of("包含新词")).hit());
        verify(mapper, times(1)).selectAllEnabled();

        // Redis 版本号升级到 2，触发自动重载并实时命中新词
        redisVersion.set("2");
        var reloadedResult = engine.check(List.of("包含新词"));
        assertTrue(reloadedResult.hit());
        assertEquals(SensitiveWordLevel.HIGH, reloadedResult.highestLevel());
        verify(mapper, times(2)).selectAllEnabled();
    }

    @Test
    @SuppressWarnings("unchecked") // Mockito mock(ValueOperations.class) 返回原始类型，仅测试桩构造。
    void bumpVersionAndReload_incrementsRedisAndGuardThrows30004OnHit() {
        SensitiveWordMapper mapper = mock(SensitiveWordMapper.class);
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        when(valueOps.increment(SensitiveWordEngine.VERSION_KEY)).thenReturn(3L);
        when(valueOps.get(SensitiveWordEngine.VERSION_KEY)).thenReturn("3");
        when(mapper.selectAllEnabled())
                .thenReturn(List.of(SensitiveWordEntity.create("违规词", SensitiveWordLevel.HIGH, "ILLEGAL", true)));

        SensitiveWordEngine engine = new SensitiveWordEngine(mapper, redisTemplate);
        assertEquals(3L, engine.bumpVersionAndReload());

        SensitiveWordGuard guard = new SensitiveWordGuard(engine::check);
        BusinessException ex = assertThrows(BusinessException.class, () -> guard.assertClean("正常标题", "含违规词内容"));
        assertEquals(ErrorCode.SENSITIVE_WORD_DETECTED, ex.getErrorCode());
        assertTrue(ex.getMessage().contains("违规词"));
    }
}
