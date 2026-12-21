package com.landfall.module.auth.internal.authentication;

import cn.dev33.satoken.config.SaTokenConfig;
import cn.dev33.satoken.exception.NotLoginException;
import cn.dev33.satoken.exception.SaTokenException;
import cn.dev33.satoken.stp.StpUtil;
import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.module.auth.AuthenticatedUser;
import com.landfall.module.auth.internal.authorization.AuthRbacCache;
import com.landfall.module.auth.internal.identity.SysUserEntity;
import com.landfall.module.auth.internal.identity.SysUserMapper;
import com.landfall.module.auth.internal.identity.UserStatus;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class AuthRequestAuthenticator {

    private final SysUserMapper sysUserMapper;
    private final AuthRbacCache authRbacCache;
    private final SaTokenConfig saTokenConfig;

    AuthRequestAuthenticator(SysUserMapper sysUserMapper, AuthRbacCache authRbacCache, SaTokenConfig saTokenConfig) {
        this.sysUserMapper = sysUserMapper;
        this.authRbacCache = authRbacCache;
        this.saTokenConfig = saTokenConfig;
    }

    public Optional<AuthenticatedSession> resolveOptional() {
        return Optional.ofNullable(resolve(true).session());
    }

    public AuthenticatedSession requireActive(boolean renewSession) {
        TokenResolution resolution = resolve(renewSession);
        if (resolution.session() == null) {
            throw new BusinessException(resolution.failureCode());
        }
        return resolution.session();
    }

    private TokenResolution resolve(boolean renewSession) {
        String token;
        try {
            token = StpUtil.getTokenValue();
        } catch (NotLoginException ex) {
            return TokenResolution.failed(ErrorCode.SESSION_EXPIRED);
        }
        if (token == null || token.isEmpty()) {
            boolean tokenSupplied = StpUtil.getTokenValueNotCut() != null;
            return TokenResolution.failed(tokenSupplied ? ErrorCode.SESSION_EXPIRED : ErrorCode.UNAUTHORIZED);
        }
        Object loginId = StpUtil.getLoginIdByToken(token);
        if (loginId == null) {
            return TokenResolution.failed(ErrorCode.SESSION_EXPIRED);
        }

        UUID userId = UUID.fromString(loginId.toString());
        SysUserEntity user = sysUserMapper.selectActiveById(userId);
        if (user == null) {
            StpUtil.logout(userId.toString());
            authRbacCache.evict(userId);
            return TokenResolution.failed(ErrorCode.SESSION_EXPIRED);
        }
        if (user.getStatus() == UserStatus.BANNED) {
            return TokenResolution.failed(ErrorCode.ACCOUNT_BANNED);
        }

        if (renewSession && saTokenConfig.getTimeout() > 0) {
            try {
                StpUtil.renewTimeout(token, saTokenConfig.getTimeout());
            } catch (SaTokenException ex) {
                return TokenResolution.failed(ErrorCode.SESSION_EXPIRED);
            }
        }

        AuthRbacCache.RbacSnapshot rbac = authRbacCache.loadForUser(userId, user.getRbacVersion());
        AuthenticatedUser principal = new AuthenticatedUser(
                userId, user.getUsername(), Set.copyOf(rbac.roles()), Set.copyOf(rbac.permissions()));
        return TokenResolution.active(new AuthenticatedSession(principal, token));
    }

    public record AuthenticatedSession(AuthenticatedUser user, String token) {}

    private record TokenResolution(AuthenticatedSession session, ErrorCode failureCode) {
        static TokenResolution active(AuthenticatedSession session) {
            return new TokenResolution(session, null);
        }

        static TokenResolution failed(ErrorCode failureCode) {
            return new TokenResolution(null, failureCode);
        }
    }
}
