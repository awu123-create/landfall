package com.landfall.module.moderation.internal;

import com.landfall.module.moderation.SensitiveCheckResult;
import java.util.Collection;
import java.util.List;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

/**
 * 基于 Redis 版本号的 DFA 词库热更新引擎。
 *
 * <p>热路径仅读取一次 Redis 版本号并与本地 {@code volatile} 快照比对，版本一致时零数据库查询；
 * 后台新增/修改/启停/删除词条时自增版本号并立即重建内存前缀树，确保全节点实时生效。
 */
@Service
class SensitiveWordEngine {

    static final String VERSION_KEY = "landfall:moderation:words:version";

    private final SensitiveWordMapper sensitiveWordMapper;
    private final StringRedisTemplate stringRedisTemplate;
    private final Object reloadLock = new Object();

    private volatile CompiledDictionary cached;

    SensitiveWordEngine(SensitiveWordMapper sensitiveWordMapper, StringRedisTemplate stringRedisTemplate) {
        this.sensitiveWordMapper = sensitiveWordMapper;
        this.stringRedisTemplate = stringRedisTemplate;
    }

    SensitiveCheckResult check(Collection<String> texts) {
        if (texts == null || texts.isEmpty()) {
            return SensitiveCheckResult.clean();
        }
        return currentMatcher().match(texts);
    }

    long bumpVersionAndReload() {
        // 低频后台写操作：先补种缺失的版本键（Redis 重启丢键后 INCR 归 1 会撞历史本地版本号），再自增。
        ensureVersionKeySeeded();
        Long nextVersion = stringRedisTemplate.opsForValue().increment(VERSION_KEY);
        long resolved = nextVersion == null ? 1L : nextVersion;
        synchronized (reloadLock) {
            CompiledDictionary local = cached;
            // 仅当自增结果不落后于已写入快照时才重建，防止持低版本号的并发线程覆盖高版本快照。
            if (local == null || resolved >= local.version()) {
                cached = new CompiledDictionary(resolved, compileFromDatabase());
            }
        }
        return resolved;
    }

    private DfaMatcher currentMatcher() {
        String rawVersion = stringRedisTemplate.opsForValue().get(VERSION_KEY);
        CompiledDictionary snapshot = cached;
        if (rawVersion != null && snapshot != null && snapshot.version() == parseVersion(rawVersion)) {
            return snapshot.matcher();
        }
        synchronized (reloadLock) {
            String latestRaw = stringRedisTemplate.opsForValue().get(VERSION_KEY);
            if (latestRaw == null) {
                ensureVersionKeySeeded();
                Long initialized = stringRedisTemplate.opsForValue().increment(VERSION_KEY);
                long version = initialized == null ? 1L : initialized;
                CompiledDictionary local = cached;
                if (local == null || version > local.version()) {
                    cached = new CompiledDictionary(version, compileFromDatabase());
                }
                return cached.matcher();
            }
            long targetVersion = parseVersion(latestRaw);
            CompiledDictionary current = cached;
            if (current == null || current.version() < targetVersion) {
                cached = new CompiledDictionary(targetVersion, compileFromDatabase());
            } else if (current.version() > targetVersion) {
                // Redis 重启后若另一时钟偏慢节点先种下更小版本，原子抬升 Redis 超越本地版本并对齐，防止后续请求永久落锁。
                Long lifted = stringRedisTemplate
                        .opsForValue()
                        .increment(VERSION_KEY, current.version() - targetVersion + 1L);
                long converged = (lifted != null && lifted > current.version()) ? lifted : current.version() + 1L;
                cached = new CompiledDictionary(converged, compileFromDatabase());
            }
            return cached.matcher();
        }
    }

    private void ensureVersionKeySeeded() {
        // 单调种子：绝不小于当前毫秒时间戳或已持有本地版本号 +1，保证补种后首次自增严格大于任何历史本地版本。
        CompiledDictionary local = cached;
        long seed = Math.max(System.currentTimeMillis(), (local == null ? 0L : local.version()) + 1L);
        stringRedisTemplate.opsForValue().setIfAbsent(VERSION_KEY, Long.toString(seed));
    }

    private DfaMatcher compileFromDatabase() {
        List<DfaMatcher.WordEntry> entries = sensitiveWordMapper.selectAllEnabled().stream()
                .map(row -> new DfaMatcher.WordEntry(row.getWord(), row.getLevel()))
                .toList();
        return DfaMatcher.compile(entries);
    }

    private static long parseVersion(String raw) {
        try {
            return Long.parseLong(raw.strip());
        } catch (NumberFormatException ex) {
            throw new IllegalStateException("Corrupted sensitive word version in Redis: " + raw, ex);
        }
    }

    private record CompiledDictionary(long version, DfaMatcher matcher) {}
}
