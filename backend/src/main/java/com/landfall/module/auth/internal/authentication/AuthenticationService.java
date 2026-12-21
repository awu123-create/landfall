package com.landfall.module.auth.internal.authentication;

import cn.dev33.satoken.stp.StpUtil;
import com.landfall.common.activity.ActivityAction;
import com.landfall.common.activity.ActivityLogRecorder;
import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.module.auth.internal.authorization.AuthRbacCache;
import com.landfall.module.auth.internal.identity.AuthUserResp;
import com.landfall.module.auth.internal.identity.SysUserEntity;
import com.landfall.module.auth.internal.identity.SysUserMapper;
import com.landfall.module.auth.internal.identity.UserStatus;
import java.util.List;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

@Service
class AuthenticationService {

    private final SysUserMapper sysUserMapper;
    private final PasswordEncoder passwordEncoder;
    private final AuthRbacCache authRbacCache;
    private final ActivityLogRecorder activityLogRecorder;

    AuthenticationService(
            SysUserMapper sysUserMapper,
            PasswordEncoder passwordEncoder,
            AuthRbacCache authRbacCache,
            ActivityLogRecorder activityLogRecorder) {
        this.sysUserMapper = sysUserMapper;
        this.passwordEncoder = passwordEncoder;
        this.authRbacCache = authRbacCache;
        this.activityLogRecorder = activityLogRecorder;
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
}
