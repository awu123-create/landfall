package com.landfall.module.auth.internal;

import cn.dev33.satoken.stp.StpUtil;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.landfall.common.activity.ActivityAction;
import com.landfall.common.activity.ActivityLogRecorder;
import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.module.auth.AuthenticatedUser;
import com.landfall.module.moderation.SensitiveWordGuard;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class AuthService {

    private static final String ROLE_USER = "ROLE_USER";

    private final SysUserMapper sysUserMapper;
    private final SysRoleMapper sysRoleMapper;
    private final SysUserRoleMapper sysUserRoleMapper;
    private final PasswordEncoder passwordEncoder;
    private final AuthRbacCache authRbacCache;
    private final ActivityLogRecorder activityLogRecorder;
    private final SensitiveWordGuard sensitiveWordGuard;
    private final TransactionTemplate transactionTemplate;

    AuthService(
            SysUserMapper sysUserMapper,
            SysRoleMapper sysRoleMapper,
            SysUserRoleMapper sysUserRoleMapper,
            PasswordEncoder passwordEncoder,
            AuthRbacCache authRbacCache,
            ActivityLogRecorder activityLogRecorder,
            SensitiveWordGuard sensitiveWordGuard,
            TransactionTemplate transactionTemplate) {
        this.sysUserMapper = sysUserMapper;
        this.sysRoleMapper = sysRoleMapper;
        this.sysUserRoleMapper = sysUserRoleMapper;
        this.passwordEncoder = passwordEncoder;
        this.authRbacCache = authRbacCache;
        this.activityLogRecorder = activityLogRecorder;
        this.sensitiveWordGuard = sensitiveWordGuard;
        this.transactionTemplate = transactionTemplate;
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
        SysUserEntity created = transactionTemplate.execute(status -> {
            SysUserEntity user = SysUserEntity.newUser(username, email, passwordHash, nickname);
            insertUserCheckingConflict(user);

            SysRoleEntity defaultRole = sysRoleMapper.selectOne(
                    Wrappers.<SysRoleEntity>lambdaQuery().eq(SysRoleEntity::getCode, ROLE_USER));
            if (defaultRole == null) {
                throw new IllegalStateException("Built-in role ROLE_USER is missing");
            }
            sysUserRoleMapper.insert(new SysUserRoleEntity(user.getId(), defaultRole.getId()));
            return user;
        });

        return AuthUserResp.from(created, List.of(ROLE_USER), List.of());
    }

    LoginResp login(LoginReq req) {
        String account = req.account().trim();
        List<SysUserEntity> matches = sysUserMapper.selectActiveByUsernameOrEmail(account, account);
        SysUserEntity user = matches.isEmpty() ? null : matches.getFirst();
        if (user == null || !passwordEncoder.matches(req.password(), user.getPasswordHash())) {
            throw new BusinessException(ErrorCode.INVALID_CREDENTIALS);
        }
        if (user.getStatus() == UserStatus.BANNED) {
            throw new BusinessException(ErrorCode.ACCOUNT_BANNED);
        }

        String token = StpUtil.createLoginSession(user.getId().toString());
        AuthRbacCache.RbacSnapshot rbac = authRbacCache.loadForUser(user.getId(), user.getRbacVersion());
        activityLogRecorder.record(user.getId(), ActivityAction.LOGIN, null);
        return new LoginResp(token, AuthUserResp.from(user, rbac.roles(), rbac.permissions()));
    }

    void logout(String token) {
        StpUtil.logoutByTokenValue(token);
    }

    void changePassword(UUID userId, ChangePasswordReq req) {
        SysUserEntity user = sysUserMapper.selectActiveById(userId);
        if (user == null) {
            throw new BusinessException(ErrorCode.SESSION_EXPIRED);
        }
        if (!passwordEncoder.matches(req.oldPassword(), user.getPasswordHash())) {
            throw new BusinessException(ErrorCode.INVALID_OLD_PASSWORD);
        }

        String newHash = passwordEncoder.encode(req.newPassword());
        // CAS：仅当库中哈希仍是本请求校验过的旧哈希时才允许改写，防止并发抢改被后到请求静默覆盖。
        int updated = sysUserMapper.update(
                null,
                Wrappers.<SysUserEntity>lambdaUpdate()
                        .eq(SysUserEntity::getId, userId)
                        .isNull(SysUserEntity::getDeletedAt)
                        .eq(SysUserEntity::getPasswordHash, user.getPasswordHash())
                        .set(SysUserEntity::getPasswordHash, newHash)
                        .set(SysUserEntity::getUpdatedAt, Instant.now()));
        if (updated == 0) {
            if (sysUserMapper.selectActiveById(userId) == null) {
                throw new BusinessException(ErrorCode.SESSION_EXPIRED);
            }
            throw new BusinessException(ErrorCode.INVALID_OLD_PASSWORD);
        }
        StpUtil.logout(userId.toString());
        authRbacCache.evict(userId);
    }

    AuthUserResp updateProfile(AuthenticatedUser currentUser, UpdateProfileReq req) {
        String nickname = req.nickname().trim();
        String bio = req.bio() == null ? "" : req.bio().trim();
        sensitiveWordGuard.assertClean(nickname, bio);

        // 定向更新昵称/简介：绝不整行回写，避免覆盖并发分支写入的 status/password_hash 等字段。
        int updated = sysUserMapper.update(
                null,
                Wrappers.<SysUserEntity>lambdaUpdate()
                        .eq(SysUserEntity::getId, currentUser.userId())
                        .isNull(SysUserEntity::getDeletedAt)
                        .set(SysUserEntity::getNickname, nickname)
                        .set(SysUserEntity::getBio, bio)
                        .set(SysUserEntity::getUpdatedAt, Instant.now()));
        if (updated == 0) {
            throw new BusinessException(ErrorCode.SESSION_EXPIRED);
        }
        return currentUserProfile(currentUser);
    }

    AuthUserResp currentUserProfile(AuthenticatedUser currentUser) {
        SysUserEntity user = sysUserMapper.selectActiveById(currentUser.userId());
        if (user == null) {
            throw new BusinessException(ErrorCode.SESSION_EXPIRED);
        }
        List<String> roles = currentUser.roleCodes().stream().sorted().toList();
        List<String> permissions =
                currentUser.permissionCodes().stream().sorted().toList();
        return AuthUserResp.from(user, roles, permissions);
    }

    private void checkActiveConflicts(String username, String email) {
        List<SysUserEntity> existing = sysUserMapper.selectActiveByUsernameOrEmail(username, email);
        for (SysUserEntity row : existing) {
            if (row.getUsername().equalsIgnoreCase(username)) {
                throw new BusinessException(ErrorCode.USERNAME_ALREADY_EXISTS);
            }
        }
        if (!existing.isEmpty()) {
            throw new BusinessException(ErrorCode.EMAIL_ALREADY_EXISTS);
        }
    }

    private void insertUserCheckingConflict(SysUserEntity user) {
        try {
            sysUserMapper.insert(user);
        } catch (DuplicateKeyException ex) {
            String message = ex.getMessage();
            if (message != null && message.contains("uk_sys_user_username_active")) {
                throw new BusinessException(ErrorCode.USERNAME_ALREADY_EXISTS);
            }
            if (message != null && message.contains("uk_sys_user_email_active")) {
                throw new BusinessException(ErrorCode.EMAIL_ALREADY_EXISTS);
            }
            throw ex;
        }
    }
}
