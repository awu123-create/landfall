package com.landfall.module.auth.internal.identity;

import cn.dev33.satoken.stp.StpUtil;
import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.module.auth.AuthenticatedUser;
import com.landfall.module.auth.internal.account.AccountUser;
import com.landfall.module.auth.internal.account.AuthAccountStore;
import com.landfall.module.auth.internal.account.AuthUserResp;
import com.landfall.module.auth.internal.account.RbacCache;
import com.landfall.module.moderation.SensitiveWordGuard;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

@Service
class IdentityService {

    private static final String ROLE_USER = "ROLE_USER";

    private final AuthAccountStore authAccountStore;
    private final PasswordEncoder passwordEncoder;
    private final RbacCache rbacCache;
    private final SensitiveWordGuard sensitiveWordGuard;

    IdentityService(
            AuthAccountStore authAccountStore,
            PasswordEncoder passwordEncoder,
            RbacCache rbacCache,
            SensitiveWordGuard sensitiveWordGuard) {
        this.authAccountStore = authAccountStore;
        this.passwordEncoder = passwordEncoder;
        this.rbacCache = rbacCache;
        this.sensitiveWordGuard = sensitiveWordGuard;
    }

    AuthUserResp register(RegisterReq req) {
        String username = req.username();
        String email = req.email().trim().toLowerCase(Locale.ROOT);
        String nickname = (req.nickname() == null || req.nickname().isBlank())
                ? username
                : req.nickname().trim();

        sensitiveWordGuard.assertClean(nickname);
        checkActiveConflicts(username, email);

        String passwordHash = passwordEncoder.encode(req.password());
        AccountUser created = authAccountStore.registerUser(username, email, passwordHash, nickname);

        return AuthUserResp.from(created, List.of(ROLE_USER), List.of());
    }

    void changePassword(UUID userId, ChangePasswordReq req) {
        AccountUser user = authAccountStore
                .findActiveById(userId)
                .orElseThrow(() -> new BusinessException(ErrorCode.SESSION_EXPIRED));
        if (!passwordEncoder.matches(req.oldPassword(), user.passwordHash())) {
            throw new BusinessException(ErrorCode.INVALID_OLD_PASSWORD);
        }

        String newHash = passwordEncoder.encode(req.newPassword());
        // CAS：仅当库中哈希仍是本请求校验过的旧哈希时才允许改写，防止并发抢改被后到请求静默覆盖。
        if (!authAccountStore.casUpdatePassword(userId, user.passwordHash(), newHash)) {
            if (authAccountStore.findActiveById(userId).isEmpty()) {
                throw new BusinessException(ErrorCode.SESSION_EXPIRED);
            }
            throw new BusinessException(ErrorCode.INVALID_OLD_PASSWORD);
        }
        StpUtil.logout(userId.toString());
        rbacCache.evict(userId);
    }

    AuthUserResp updateProfile(AuthenticatedUser currentUser, UpdateProfileReq req) {
        String nickname = req.nickname().trim();
        String bio = req.bio() == null ? "" : req.bio().trim();
        sensitiveWordGuard.assertClean(nickname, bio);

        // 定向更新昵称/简介：绝不整行回写，避免覆盖并发分支写入的 status/password_hash 等字段。
        if (!authAccountStore.updateProfile(currentUser.userId(), nickname, bio)) {
            throw new BusinessException(ErrorCode.SESSION_EXPIRED);
        }
        return currentUserProfile(currentUser);
    }

    AuthUserResp currentUserProfile(AuthenticatedUser currentUser) {
        AccountUser user = authAccountStore
                .findActiveById(currentUser.userId())
                .orElseThrow(() -> new BusinessException(ErrorCode.SESSION_EXPIRED));
        List<String> roles = currentUser.roleCodes().stream().sorted().toList();
        List<String> permissions =
                currentUser.permissionCodes().stream().sorted().toList();
        return AuthUserResp.from(user, roles, permissions);
    }

    private void checkActiveConflicts(String username, String email) {
        List<AccountUser> existing = authAccountStore.findActiveByUsernameOrEmail(username, email);
        for (AccountUser row : existing) {
            if (row.username().equalsIgnoreCase(username)) {
                throw new BusinessException(ErrorCode.USERNAME_ALREADY_EXISTS);
            }
        }
        if (!existing.isEmpty()) {
            throw new BusinessException(ErrorCode.EMAIL_ALREADY_EXISTS);
        }
    }
}
