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

import cn.dev33.satoken.stp.StpUtil;
import com.landfall.common.activity.ActivityAction;
import com.landfall.common.activity.ActivityLogRecorder;
import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.module.auth.internal.account.AccountUser;
import com.landfall.module.auth.internal.account.AuthAccountStore;
import com.landfall.module.auth.internal.account.RbacCache;
import com.landfall.module.auth.internal.account.RbacSnapshot;
import com.landfall.module.auth.internal.account.UserStatus;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.springframework.security.crypto.password.PasswordEncoder;

class AuthenticationServiceTest {

    private static final UUID USER_ID = UUID.fromString("0196f0b2-6e00-7000-8000-000000000001");
    private static final String PASSWORD_HASH = "hashed-password";
    private static final String NEW_TOKEN = "new-token-value";

    private final AuthAccountStore authAccountStore = mock(AuthAccountStore.class);
    private final PasswordEncoder passwordEncoder = mock(PasswordEncoder.class);
    private final RbacCache rbacCache = mock(RbacCache.class);
    private final ActivityLogRecorder activityLogRecorder = mock(ActivityLogRecorder.class);
    private final BannedTokenRegistry bannedTokenRegistry = mock(BannedTokenRegistry.class);
    private final AuthenticationService service = new AuthenticationService(
            authAccountStore, passwordEncoder, rbacCache, activityLogRecorder, bannedTokenRegistry);

    @Test
    void login_normalAccountAfterRecheck_returnsTokenAndRecordsActivity() {
        AccountUser normal = account(UserStatus.NORMAL);
        when(authAccountStore.findLoginAccount("alice")).thenReturn(Optional.of(normal));
        when(passwordEncoder.matches("Secret123", PASSWORD_HASH)).thenReturn(true);
        when(authAccountStore.findActiveById(USER_ID)).thenReturn(Optional.of(normal));
        when(rbacCache.loadForUser(USER_ID, 7L))
                .thenReturn(new RbacSnapshot(7L, List.of("ROLE_USER"), List.of("post:read")));
        try (MockedStatic<StpUtil> stp = mockStatic(StpUtil.class)) {
            stp.when(() -> StpUtil.createLoginSession(USER_ID.toString())).thenReturn(NEW_TOKEN);

            LoginResp resp = service.login(new LoginReq("alice", "Secret123"));

            assertEquals(NEW_TOKEN, resp.token());
            assertEquals(USER_ID, resp.user().userId());
            assertEquals(UserStatus.NORMAL, resp.user().status());
            assertEquals(List.of("ROLE_USER"), resp.user().roles());
            assertEquals(List.of("post:read"), resp.user().permissions());
            verify(activityLogRecorder).record(USER_ID, ActivityAction.LOGIN, null);
            verifyNoInteractions(bannedTokenRegistry);
            stp.verify(() -> StpUtil.logoutByTokenValue(anyString()), never());
        }
    }

    @Test
    void login_accountBannedAfterRecheck_revokesMarkedTokenAndRejects() {
        when(authAccountStore.findLoginAccount("alice")).thenReturn(Optional.of(account(UserStatus.NORMAL)));
        when(passwordEncoder.matches("Secret123", PASSWORD_HASH)).thenReturn(true);
        when(authAccountStore.findActiveById(USER_ID)).thenReturn(Optional.of(account(UserStatus.BANNED)));
        try (MockedStatic<StpUtil> stp = mockStatic(StpUtil.class)) {
            stp.when(() -> StpUtil.createLoginSession(USER_ID.toString())).thenReturn(NEW_TOKEN);

            BusinessException ex =
                    assertThrows(BusinessException.class, () -> service.login(new LoginReq("alice", "Secret123")));

            assertEquals(ErrorCode.ACCOUNT_BANNED, ex.getErrorCode());
            verify(bannedTokenRegistry).revokeAndMarkToken(NEW_TOKEN);
            verifyNoInteractions(rbacCache, activityLogRecorder);
            stp.verify(() -> StpUtil.logoutByTokenValue(anyString()), never());
        }
    }

    @Test
    void login_accountSoftDeletedAfterRecheck_logsOutWithoutBanMarkAndRejects() {
        when(authAccountStore.findLoginAccount("alice")).thenReturn(Optional.of(account(UserStatus.NORMAL)));
        when(passwordEncoder.matches("Secret123", PASSWORD_HASH)).thenReturn(true);
        when(authAccountStore.findActiveById(USER_ID)).thenReturn(Optional.empty());
        try (MockedStatic<StpUtil> stp = mockStatic(StpUtil.class)) {
            stp.when(() -> StpUtil.createLoginSession(USER_ID.toString())).thenReturn(NEW_TOKEN);

            BusinessException ex =
                    assertThrows(BusinessException.class, () -> service.login(new LoginReq("alice", "Secret123")));

            assertEquals(ErrorCode.SESSION_EXPIRED, ex.getErrorCode());
            stp.verify(() -> StpUtil.logoutByTokenValue(NEW_TOKEN));
            verifyNoInteractions(bannedTokenRegistry, rbacCache, activityLogRecorder);
        }
    }

    private static AccountUser account(UserStatus status) {
        return new AccountUser(
                USER_ID,
                "alice",
                "alice@landfall.dev",
                PASSWORD_HASH,
                "alice",
                null,
                "",
                status,
                7L,
                Instant.EPOCH,
                Instant.EPOCH);
    }
}
