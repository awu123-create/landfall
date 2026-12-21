package com.landfall.module.auth.internal.authorization;

import cn.dev33.satoken.stp.StpInterface;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.landfall.module.auth.AuthenticatedUser;
import com.landfall.module.auth.internal.config.AuthConfig;
import com.landfall.module.auth.internal.config.AuthProperties;
import com.landfall.module.auth.internal.identity.SysUserEntity;
import com.landfall.module.auth.internal.identity.SysUserMapper;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

@Component
public class AuthRbacCache implements StpInterface {

    public static final String KEY_PREFIX = "landfall:auth:rbac:";

    private final SysUserMapper sysUserMapper;
    private final SysUserRoleMapper sysUserRoleMapper;
    private final StringRedisTemplate stringRedisTemplate;
    private final ObjectMapper objectMapper;
    private final AuthProperties authProperties;

    AuthRbacCache(
            SysUserMapper sysUserMapper,
            SysUserRoleMapper sysUserRoleMapper,
            StringRedisTemplate stringRedisTemplate,
            ObjectMapper objectMapper,
            AuthProperties authProperties) {
        this.sysUserMapper = sysUserMapper;
        this.sysUserRoleMapper = sysUserRoleMapper;
        this.stringRedisTemplate = stringRedisTemplate;
        this.objectMapper = objectMapper;
        this.authProperties = authProperties;
    }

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

        List<SysUserRoleMapper.RolePermissionRow> rows = sysUserRoleMapper.selectRolePermissionsByUserId(userId);
        List<String> roles = rows.stream()
                .map(SysUserRoleMapper.RolePermissionRow::roleCode)
                .distinct()
                .sorted()
                .toList();
        List<String> permissions = rows.stream()
                .map(SysUserRoleMapper.RolePermissionRow::permissionCode)
                .filter(Objects::nonNull)
                .distinct()
                .sorted()
                .toList();
        RbacSnapshot loaded = new RbacSnapshot(expectedRbacVersion, roles, permissions);
        stringRedisTemplate.opsForValue().set(key, serialize(loaded), authProperties.permissionCacheTtl());
        return loaded;
    }

    public void evict(UUID userId) {
        stringRedisTemplate.delete(KEY_PREFIX + userId);
    }

    void evictAll(Collection<UUID> userIds) {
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
        Optional<AuthenticatedUser> requestUser = AuthConfig.currentUser();
        if (requestUser.isPresent() && userId.equals(requestUser.get().userId())) {
            return List.copyOf(requestUser.get().permissionCodes());
        }
        SysUserEntity user = sysUserMapper.selectActiveById(userId);
        if (user == null) {
            return List.of();
        }
        return loadForUser(userId, user.getRbacVersion()).permissions();
    }

    @Override
    public List<String> getRoleList(Object loginId, String loginType) {
        UUID userId = UUID.fromString(loginId.toString());
        Optional<AuthenticatedUser> requestUser = AuthConfig.currentUser();
        if (requestUser.isPresent() && userId.equals(requestUser.get().userId())) {
            return List.copyOf(requestUser.get().roleCodes());
        }
        SysUserEntity user = sysUserMapper.selectActiveById(userId);
        if (user == null) {
            return List.of();
        }
        return loadForUser(userId, user.getRbacVersion()).roles();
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

    public record RbacSnapshot(long rbacVersion, List<String> roles, List<String> permissions) {}
}
