package com.landfall.module.auth.internal.admin;

import cn.dev33.satoken.stp.StpUtil;
import com.landfall.common.api.PageQuery;
import com.landfall.common.api.PageResult;
import com.landfall.common.api.PaginationProperties;
import com.landfall.common.persistence.SqlPatterns;
import com.landfall.module.auth.internal.account.AccountUser;
import com.landfall.module.auth.internal.account.AuthAccountStore;
import com.landfall.module.auth.internal.account.AuthRbacStore;
import com.landfall.module.auth.internal.account.RbacCache;
import com.landfall.module.auth.internal.account.RoleBinding;
import com.landfall.module.auth.internal.account.UserStatus;
import com.landfall.module.auth.internal.authentication.BannedTokenRegistry;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

@Service
class AdminUserService {

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final int TEMP_PASSWORD_LENGTH = 12;
    private static final String TEMP_PASSWORD_ALPHABET =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";

    private final AuthAccountStore authAccountStore;
    private final AuthRbacStore authRbacStore;
    private final PasswordEncoder passwordEncoder;
    private final RbacCache rbacCache;
    private final PaginationProperties paginationProperties;
    private final BannedTokenRegistry bannedTokenRegistry;

    AdminUserService(
            AuthAccountStore authAccountStore,
            AuthRbacStore authRbacStore,
            PasswordEncoder passwordEncoder,
            RbacCache rbacCache,
            PaginationProperties paginationProperties,
            BannedTokenRegistry bannedTokenRegistry) {
        this.authAccountStore = authAccountStore;
        this.authRbacStore = authRbacStore;
        this.passwordEncoder = passwordEncoder;
        this.rbacCache = rbacCache;
        this.paginationProperties = paginationProperties;
        this.bannedTokenRegistry = bannedTokenRegistry;
    }

    PageResult<AdminUserResp> listUsers(String keyword, UserStatus status, Integer page, Integer pageSize) {
        PageQuery query = paginationProperties.resolve(page, pageSize);
        String keywordPattern = SqlPatterns.containsIlike(keyword);
        long total = authAccountStore.countActiveFiltered(keywordPattern, status);
        if (total == 0L) {
            return PageResult.of(List.of(), query, total);
        }
        List<AccountUser> users =
                authAccountStore.findActiveFilteredPage(keywordPattern, status, query.pageSize(), query.offset());
        if (users.isEmpty()) {
            return PageResult.of(List.of(), query, total);
        }
        // 最多 3 条 SQL（count + page + 角色批量 JOIN），内存分组组装，杜绝 N+1。
        Map<UUID, List<AdminUserRoleResp>> rolesByUser = new HashMap<>();
        for (RoleBinding row : authRbacStore.findRoleBindingsByUserIds(
                users.stream().map(AccountUser::id).toList())) {
            rolesByUser
                    .computeIfAbsent(row.userId(), key -> new ArrayList<>())
                    .add(new AdminUserRoleResp(row.roleId(), row.roleCode(), row.roleName()));
        }
        List<AdminUserResp> items = users.stream()
                .map(user -> AdminUserResp.from(user, rolesByUser.getOrDefault(user.id(), List.of())))
                .toList();
        return PageResult.of(items, query, total);
    }

    void updateStatus(UUID operatorId, UUID userId, UpdateUserStatusReq req) {
        authAccountStore.updateStatus(operatorId, userId, req.status());
        // 仅封禁产生踢下线与缓存副作用；副作用在事务提交成功后执行，先写标记再撤销会话，异常继续上抛。
        if (req.status() == UserStatus.BANNED) {
            List<String> tokens = bannedTokenRegistry.snapshotTokens(userId);
            bannedTokenRegistry.markBannedTokens(tokens);
            bannedTokenRegistry.revokeTokens(tokens);
            rbacCache.evict(userId);
        }
    }

    ResetPasswordResp resetPassword(UUID operatorId, UUID userId) {
        // BCrypt 计算留在事务外，避免慢哈希占用 DB 行锁；允许管理员对自己重置。
        String tempPassword = generateTemporaryPassword();
        String passwordHash = passwordEncoder.encode(tempPassword);
        authAccountStore.resetPassword(operatorId, userId, passwordHash);
        invalidateSession(userId);
        return new ResetPasswordResp(tempPassword);
    }

    void deleteUser(UUID operatorId, UUID userId) {
        authAccountStore.softDeleteUser(operatorId, userId);
        // 逻辑软删：不物理删行、不清 sys_user_role，仅全端踢下线并清缓存。
        invalidateSession(userId);
    }

    void replaceRoles(UUID operatorId, UUID userId, ReplaceUserRolesReq req) {
        authAccountStore.replaceUserRoles(operatorId, userId, req.roleIds());
        // 角色覆盖仅清权限缓存，不踢下线，在线会话下一次鉴权重载新角色。
        rbacCache.evict(userId);
    }

    static String generateTemporaryPassword() {
        // 拒绝采样：整串重新生成直到同时覆盖大写、小写与数字，避免削弱熵的组合修补。
        while (true) {
            StringBuilder candidate = new StringBuilder(TEMP_PASSWORD_LENGTH);
            boolean hasUpper = false;
            boolean hasLower = false;
            boolean hasDigit = false;
            for (int i = 0; i < TEMP_PASSWORD_LENGTH; i++) {
                char next = TEMP_PASSWORD_ALPHABET.charAt(SECURE_RANDOM.nextInt(TEMP_PASSWORD_ALPHABET.length()));
                candidate.append(next);
                if (Character.isUpperCase(next)) {
                    hasUpper = true;
                } else if (Character.isLowerCase(next)) {
                    hasLower = true;
                } else {
                    hasDigit = true;
                }
            }
            if (hasUpper && hasLower && hasDigit) {
                return candidate.toString();
            }
        }
    }

    private void invalidateSession(UUID userId) {
        StpUtil.logout(userId.toString());
        rbacCache.evict(userId);
    }
}
