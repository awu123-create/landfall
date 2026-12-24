package com.landfall.module.auth.internal.authentication;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import cn.dev33.satoken.config.SaTokenConfig;
import cn.dev33.satoken.stp.StpUtil;
import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.module.auth.internal.account.AuthAccountStore;
import com.landfall.module.auth.internal.account.RbacCache;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;

class AuthRequestAuthenticatorTest {

    private final AuthAccountStore authAccountStore = mock(AuthAccountStore.class);
    private final RbacCache rbacCache = mock(RbacCache.class);
    private final BannedTokenRegistry bannedTokenRegistry = mock(BannedTokenRegistry.class);
    private final AuthRequestAuthenticator authenticator =
            new AuthRequestAuthenticator(authAccountStore, rbacCache, new SaTokenConfig(), bannedTokenRegistry);

    @ParameterizedTest
    @ValueSource(strings = {" ", "   ", "forged-token", "A"})
    void malformedOrBlankToken_isRejectedBeforeSessionLookup(String token) {
        try (MockedStatic<StpUtil> stp = mockStatic(StpUtil.class)) {
            stp.when(StpUtil::getTokenValue).thenReturn(token);

            BusinessException ex = assertThrows(BusinessException.class, () -> authenticator.requireActive(false));

            assertEquals(ErrorCode.SESSION_EXPIRED, ex.getErrorCode());
            stp.verify(() -> StpUtil.getLoginIdByToken(anyString()), never());
            verifyNoInteractions(authAccountStore, rbacCache, bannedTokenRegistry);
        }
    }

    @Test
    void suppliedEmptyToken_isRejectedBeforeSessionLookup() {
        try (MockedStatic<StpUtil> stp = mockStatic(StpUtil.class)) {
            stp.when(StpUtil::getTokenValue).thenReturn("");
            stp.when(StpUtil::getTokenValueNotCut).thenReturn("Bearer ");

            BusinessException ex = assertThrows(BusinessException.class, () -> authenticator.requireActive(false));

            assertEquals(ErrorCode.SESSION_EXPIRED, ex.getErrorCode());
            stp.verify(() -> StpUtil.getLoginIdByToken(anyString()), never());
            verifyNoInteractions(authAccountStore, rbacCache, bannedTokenRegistry);
        }
    }

    @Test
    void missingToken_isRejectedAsUnauthorizedBeforeSessionLookup() {
        try (MockedStatic<StpUtil> stp = mockStatic(StpUtil.class)) {
            stp.when(StpUtil::getTokenValue).thenReturn(null);
            stp.when(StpUtil::getTokenValueNotCut).thenReturn(null);

            BusinessException ex = assertThrows(BusinessException.class, () -> authenticator.requireActive(false));

            assertEquals(ErrorCode.UNAUTHORIZED, ex.getErrorCode());
            stp.verify(() -> StpUtil.getLoginIdByToken(anyString()), never());
            verifyNoInteractions(authAccountStore, rbacCache, bannedTokenRegistry);
        }
    }

    @Test
    void missingSessionWithBanMark_isRejectedAsAccountBanned() {
        String token = "A".repeat(43);
        when(bannedTokenRegistry.isBanKicked(token)).thenReturn(true);
        try (MockedStatic<StpUtil> stp = mockStatic(StpUtil.class)) {
            stp.when(StpUtil::getTokenValue).thenReturn(token);
            stp.when(() -> StpUtil.getLoginIdByToken(token)).thenReturn(null);

            BusinessException ex = assertThrows(BusinessException.class, () -> authenticator.requireActive(false));

            assertEquals(ErrorCode.ACCOUNT_BANNED, ex.getErrorCode());
            verify(bannedTokenRegistry).isBanKicked(token);
            verifyNoInteractions(authAccountStore, rbacCache);
        }
    }

    @Test
    void missingSessionWithoutBanMark_isRejectedAsSessionExpired() {
        String token = "A".repeat(43);
        when(bannedTokenRegistry.isBanKicked(token)).thenReturn(false);
        try (MockedStatic<StpUtil> stp = mockStatic(StpUtil.class)) {
            stp.when(StpUtil::getTokenValue).thenReturn(token);
            stp.when(() -> StpUtil.getLoginIdByToken(token)).thenReturn(null);

            BusinessException ex = assertThrows(BusinessException.class, () -> authenticator.requireActive(false));

            assertEquals(ErrorCode.SESSION_EXPIRED, ex.getErrorCode());
            verify(bannedTokenRegistry).isBanKicked(token);
            verifyNoInteractions(authAccountStore, rbacCache);
        }
    }
}
