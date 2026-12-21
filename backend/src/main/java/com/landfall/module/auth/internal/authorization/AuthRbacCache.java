package com.landfall.module.auth.internal.authorization;

import cn.dev33.satoken.stp.StpInterface;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.landfall.module.auth.AuthContext;
import com.landfall.module.auth.AuthenticatedUser;
import com.landfall.module.auth.internal.account.AccountUser;
import com.landfall.module.auth.internal.account.AuthAccountStore;
import com.landfall.module.auth.internal.account.AuthRbacStore;
import com.landfall.module.auth.internal.account.RbacCache;
import com.landfall.module.auth.internal.account.RbacSnapshot;
import com.landfall.module.auth.internal.account.UserRolePermissionRow;
import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.redis.core.StringRedisTemplate;

public class AuthRbacCache implements StpInterface, RbacCache {

    public static final String KEY_PREFIX = "landfall:auth:rbac:";

    private final AuthAccountStore authAccountStore;
    private final AuthRbacStore authRbacStore;
    private final StringRedisTemplate stringRedisTemplate;
    private final ObjectMapper objectMapper;
    private final AuthContext authContext;
    private final Duration permissionCacheTtl;

    public AuthRbacCache(
            AuthAccountStore authAccountStore,
            AuthRbacStore authRbacStore,
            StringRedisTemplate stringRedisTemplate,
            ObjectMapper objectMapper,
            AuthContext authContext,
            Duration permissionCacheTtl) {
        this.authAccountStore = authAccountStore;
        this.authRbacStore = authRbacStore;
        this.stringRedisTemplate = stringRedisTemplate;
        this.objectMapper = objectMapper;
        this.authContext = authContext;
        this.permissionCacheTtl = permissionCacheTtl;
    }

    @Override
    public RbacSnapshot loadForUser(UUID userId, long expectedRbacVersion) {
        String key = KEY_PREFIX + userId;
        String cached = stringRedisTemplate.opsForValue().get(key);
        if (cached != null) {
            RbacSnapshot snapshot = deserialize(cached);
            // 版本不符（撤权后旧请求晚写回旧快照）视作未命中，防止过期权限复活。
            if (snapshot.rbacVersion() == expectedRbacVersion) {
                return snapshot;
            }
        }

        List<UserRolePermissionRow> rows = authRbacStore.findRolePermissionsByUserId(userId);
        List<String> roles = rows.stream()
                .map(UserRolePermissionRow::roleCode)
                .distinct()
                .sorted()
                .toList();
        List<String> permissions = rows.stream()
                .map(UserRolePermissionRow::permissionCode)
                .filter(Objects::nonNull)
                .distinct()
                .sorted()
                .toList();
        RbacSnapshot loaded = new RbacSnapshot(expectedRbacVersion, roles, permissions);
        stringRedisTemplate.opsForValue().set(key, serialize(loaded), permissionCacheTtl);
        return loaded;
    }

    @Override
    public void evict(UUID userId) {
        stringRedisTemplate.delete(KEY_PREFIX + userId);
    }

    @Override
    public void evictAll(Collection<UUID> userIds) {
        if (userIds.isEmpty()) {
            return;
        }
        List<String> keys =
                userIds.stream().distinct().map(id -> KEY_PREFIX + id).toList();
        stringRedisTemplate.delete(keys);
    }

    @Override
    public List<String> getPermissionList(Object loginId, String loginType) {
        UUID userId = UUID.fromString(loginId.toString());
        Optional<AuthenticatedUser> requestUser = authContext.currentUser();
        if (requestUser.isPresent() && userId.equals(requestUser.get().userId())) {
            return List.copyOf(requestUser.get().permissionCodes());
        }
        Optional<AccountUser> user = authAccountStore.findActiveById(userId);
        if (user.isEmpty()) {
            return List.of();
        }
        return loadForUser(userId, user.get().rbacVersion()).permissions();
    }

    @Override
    public List<String> getRoleList(Object loginId, String loginType) {
        UUID userId = UUID.fromString(loginId.toString());
        Optional<AuthenticatedUser> requestUser = authContext.currentUser();
        if (requestUser.isPresent() && userId.equals(requestUser.get().userId())) {
            return List.copyOf(requestUser.get().roleCodes());
        }
        Optional<AccountUser> user = authAccountStore.findActiveById(userId);
        if (user.isEmpty()) {
            return List.of();
        }
        return loadForUser(userId, user.get().rbacVersion()).roles();
    }

    private String serialize(RbacSnapshot snapshot) {
        try {
            return objectMapper.writeValueAsString(snapshot);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize RBAC snapshot", ex);
        }
    }

    private RbacSnapshot deserialize(String raw) {
        try {
            return objectMapper.readValue(raw, RbacSnapshot.class);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to deserialize RBAC snapshot", ex);
        }
    }
}
