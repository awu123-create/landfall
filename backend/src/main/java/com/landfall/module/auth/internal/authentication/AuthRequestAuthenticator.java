package com.landfall.module.auth.internal.authentication;

import cn.dev33.satoken.config.SaTokenConfig;
import cn.dev33.satoken.exception.SaTokenException;
import cn.dev33.satoken.stp.StpUtil;
import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.module.auth.AuthenticatedUser;
import com.landfall.module.auth.internal.account.AccountUser;
import com.landfall.module.auth.internal.account.AuthAccountStore;
import com.landfall.module.auth.internal.account.RbacCache;
import com.landfall.module.auth.internal.account.RbacSnapshot;
import com.landfall.module.auth.internal.account.UserStatus;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class AuthRequestAuthenticator {

    private final AuthAccountStore authAccountStore;
    private final RbacCache rbacCache;
    private final SaTokenConfig saTokenConfig;
    private final BannedTokenRegistry bannedTokenRegistry;

    AuthRequestAuthenticator(
            AuthAccountStore authAccountStore,
            RbacCache rbacCache,
            SaTokenConfig saTokenConfig,
            BannedTokenRegistry bannedTokenRegistry) {
        this.authAccountStore = authAccountStore;
        this.rbacCache = rbacCache;
        this.saTokenConfig = saTokenConfig;
        this.bannedTokenRegistry = bannedTokenRegistry;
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
        String token = StpUtil.getTokenValue();
        if (token == null || token.isEmpty()) {
            boolean tokenSupplied = StpUtil.getTokenValueNotCut() != null;
            return TokenResolution.failed(tokenSupplied ? ErrorCode.SESSION_EXPIRED : ErrorCode.UNAUTHORIZED);
        }
        if (!OpaqueTokenCodec.isWellFormed(token)) {
            return TokenResolution.failed(ErrorCode.SESSION_EXPIRED);
        }
        Object loginId = StpUtil.getLoginIdByToken(token);
        if (loginId == null) {
            return TokenResolution.failed(
                    bannedTokenRegistry.isBanKicked(token) ? ErrorCode.ACCOUNT_BANNED : ErrorCode.SESSION_EXPIRED);
        }

        UUID userId = UUID.fromString(loginId.toString());
        AccountUser user = authAccountStore.findActiveById(userId).orElse(null);
        if (user == null) {
            StpUtil.logout(userId.toString());
            rbacCache.evict(userId);
            return TokenResolution.failed(ErrorCode.SESSION_EXPIRED);
        }
        if (user.status() == UserStatus.BANNED) {
            return TokenResolution.failed(ErrorCode.ACCOUNT_BANNED);
        }

        if (renewSession && saTokenConfig.getTimeout() > 0) {
            try {
                StpUtil.renewTimeout(token, saTokenConfig.getTimeout());
            } catch (SaTokenException ex) {
                return TokenResolution.failed(ErrorCode.SESSION_EXPIRED);
            }
        }

        RbacSnapshot rbac = rbacCache.loadForUser(userId, user.rbacVersion());
        AuthenticatedUser principal = new AuthenticatedUser(
                userId, user.username(), Set.copyOf(rbac.roles()), Set.copyOf(rbac.permissions()));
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
