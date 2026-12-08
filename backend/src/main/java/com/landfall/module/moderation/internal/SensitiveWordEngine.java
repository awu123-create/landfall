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
        Long nextVersion = stringRedisTemplate.opsForValue().increment(VERSION_KEY);
        long resolved = nextVersion == null ? 1L : nextVersion;
        synchronized (reloadLock) {
            cached = new CompiledDictionary(resolved, compileFromDatabase());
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
                Long initialized = stringRedisTemplate.opsForValue().increment(VERSION_KEY);
                long version = initialized == null ? 1L : initialized;
                CompiledDictionary rebuilt = new CompiledDictionary(version, compileFromDatabase());
                cached = rebuilt;
                return rebuilt.matcher();
            }
            long targetVersion = parseVersion(latestRaw);
            CompiledDictionary current = cached;
            if (current == null || current.version() != targetVersion) {
                current = new CompiledDictionary(targetVersion, compileFromDatabase());
                cached = current;
            }
            return current.matcher();
        }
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
