package com.landfall.module.auth.internal.authentication;

import cn.dev33.satoken.stp.StpUtil;
import com.landfall.common.activity.ActivityAction;
import com.landfall.common.activity.ActivityLogRecorder;
import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.module.auth.internal.account.AccountUser;
import com.landfall.module.auth.internal.account.AuthAccountStore;
import com.landfall.module.auth.internal.account.AuthUserResp;
import com.landfall.module.auth.internal.account.RbacCache;
import com.landfall.module.auth.internal.account.RbacSnapshot;
import com.landfall.module.auth.internal.account.UserStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

@Service
class AuthenticationService {

    private final AuthAccountStore authAccountStore;
    private final PasswordEncoder passwordEncoder;
    private final RbacCache rbacCache;
    private final ActivityLogRecorder activityLogRecorder;
    private final BannedTokenRegistry bannedTokenRegistry;

    AuthenticationService(
            AuthAccountStore authAccountStore,
            PasswordEncoder passwordEncoder,
            RbacCache rbacCache,
            ActivityLogRecorder activityLogRecorder,
            BannedTokenRegistry bannedTokenRegistry) {
        this.authAccountStore = authAccountStore;
        this.passwordEncoder = passwordEncoder;
        this.rbacCache = rbacCache;
        this.activityLogRecorder = activityLogRecorder;
        this.bannedTokenRegistry = bannedTokenRegistry;
    }

    LoginResp login(LoginReq req) {
        String account = req.account().trim();
        AccountUser user = authAccountStore.findLoginAccount(account).orElse(null);
        if (user == null || !passwordEncoder.matches(req.password(), user.passwordHash())) {
            throw new BusinessException(ErrorCode.INVALID_CREDENTIALS);
        }
        if (user.status() == UserStatus.BANNED) {
            throw new BusinessException(ErrorCode.ACCOUNT_BANNED);
        }

        String token = StpUtil.createLoginSession(user.id().toString());
        AccountUser fresh = authAccountStore.findActiveById(user.id()).orElse(null);
        if (fresh == null) {
            StpUtil.logoutByTokenValue(token);
            throw new BusinessException(ErrorCode.SESSION_EXPIRED);
        }
        if (fresh.status() == UserStatus.BANNED) {
            bannedTokenRegistry.revokeAndMarkToken(token);
            throw new BusinessException(ErrorCode.ACCOUNT_BANNED);
        }
        RbacSnapshot rbac = rbacCache.loadForUser(user.id(), fresh.rbacVersion());
        activityLogRecorder.record(user.id(), ActivityAction.LOGIN, null);
        return new LoginResp(token, AuthUserResp.from(fresh, rbac.roles(), rbac.permissions()));
    }

    void logout(String token) {
        StpUtil.logoutByTokenValue(token);
    }
}
