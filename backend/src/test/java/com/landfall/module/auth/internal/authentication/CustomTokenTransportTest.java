package com.landfall.module.auth.internal.authentication;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import cn.dev33.satoken.SaManager;
import cn.dev33.satoken.annotation.SaCheckPermission;
import cn.dev33.satoken.config.SaTokenConfig;
import cn.dev33.satoken.context.SaHolder;
import cn.dev33.satoken.context.SaTokenContext;
import cn.dev33.satoken.context.SaTokenContextForThreadLocal;
import cn.dev33.satoken.context.mock.SaRequestForMock;
import cn.dev33.satoken.context.mock.SaTokenContextMockUtil;
import cn.dev33.satoken.exception.NotPermissionException;
import cn.dev33.satoken.fun.strategy.SaCreateTokenFunction;
import cn.dev33.satoken.stp.StpInterface;
import cn.dev33.satoken.stp.StpUtil;
import cn.dev33.satoken.strategy.SaAnnotationStrategy;
import cn.dev33.satoken.strategy.SaStrategy;
import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.module.auth.internal.account.AccountUser;
import com.landfall.module.auth.internal.account.AuthAccountStore;
import com.landfall.module.auth.internal.account.RbacCache;
import com.landfall.module.auth.internal.account.RbacConstants;
import com.landfall.module.auth.internal.account.RbacSnapshot;
import com.landfall.module.auth.internal.account.UserStatus;
import java.lang.reflect.Method;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * 免容器单测：在自定义 token-name / token-prefix 下，用真实 Sa-Token 配置与原生 API 验证
 * {@link AuthRequestAuthenticator} 会话解析、{@code @SaCheckPermission} 注解鉴权与默认 Authorization 头反例。
 */
class CustomTokenTransportTest {

    private static final String TOKEN_HEADER = "X-Landfall-Token";
    private static final String TOKEN_PREFIX = "Token";
    private static final String REQUIRED_PERMISSION = RbacConstants.PERMISSION_ADMIN_USER_MANAGE;
    private static final long RBAC_VERSION = 7L;

    @Test
    void customHeaderAndPrefix_resolveThroughAuthenticatorAndSaAnnotationPermissionCheck() throws Exception {
        UUID adminId = UUID.randomUUID();
        UUID plainId = UUID.randomUUID();
        AuthAccountStore authAccountStore = mock(AuthAccountStore.class);
        RbacCache rbacCache = mock(RbacCache.class);
        AccountUser admin = accountUser(adminId, "admin_user");
        AccountUser plain = accountUser(plainId, "plain_user");
        when(authAccountStore.findActiveById(adminId)).thenReturn(Optional.of(admin));
        when(authAccountStore.findActiveById(plainId)).thenReturn(Optional.of(plain));
        when(rbacCache.loadForUser(adminId, RBAC_VERSION))
                .thenReturn(new RbacSnapshot(
                        RBAC_VERSION, List.of(RbacConstants.ROLE_ADMIN), List.of(REQUIRED_PERMISSION)));
        when(rbacCache.loadForUser(plainId, RBAC_VERSION))
                .thenReturn(new RbacSnapshot(RBAC_VERSION, List.of("ROLE_USER"), List.of()));

        RbacStpInterface stpInterface = new RbacStpInterface(
                Map.of(adminId.toString(), List.of(REQUIRED_PERMISSION)),
                Map.of(adminId.toString(), List.of(RbacConstants.ROLE_ADMIN)));

        withCustomTokenTransport(stpInterface, config -> {
            AuthRequestAuthenticator authenticator =
                    new AuthRequestAuthenticator(authAccountStore, rbacCache, config, mock(BannedTokenRegistry.class));
            String adminToken = StpUtil.createLoginSession(adminId.toString());
            assertTrue(OpaqueTokenCodec.isWellFormed(adminToken));
            assertEquals(43, adminToken.length());

            SaRequestForMock request = (SaRequestForMock) SaHolder.getRequest();
            request.headerMap = Map.of(TOKEN_HEADER, TOKEN_PREFIX + " " + adminToken);
            assertEquals(TOKEN_PREFIX + " " + adminToken, StpUtil.getTokenValueNotCut());

            AuthRequestAuthenticator.AuthenticatedSession session = authenticator.requireActive(false);
            assertEquals(adminId, session.user().userId());
            assertEquals(Set.of(RbacConstants.ROLE_ADMIN), session.user().roleCodes());
            assertEquals(Set.of(REQUIRED_PERMISSION), session.user().permissionCodes());
            assertEquals(adminToken, session.token());
            verify(authAccountStore).findActiveById(adminId);
            verify(rbacCache).loadForUser(adminId, RBAC_VERSION);

            Method protectedMethod = ProtectedEndpoint.class.getDeclaredMethod("requiresAdminUserManage");
            assertDoesNotThrow(() -> SaAnnotationStrategy.instance.checkMethodAnnotation.accept(protectedMethod));

            String plainToken = StpUtil.createLoginSession(plainId.toString());
            request.headerMap = Map.of(TOKEN_HEADER, TOKEN_PREFIX + " " + plainToken);
            NotPermissionException denied = assertThrows(
                    NotPermissionException.class,
                    () -> SaAnnotationStrategy.instance.checkMethodAnnotation.accept(protectedMethod));
            assertEquals(REQUIRED_PERMISSION, denied.getPermission());
        });
    }

    @Test
    void defaultAuthorizationBearerHeader_isNotAcceptedUnderCustomTokenConfig() throws Exception {
        UUID userId = UUID.randomUUID();
        AuthAccountStore authAccountStore = mock(AuthAccountStore.class);
        RbacCache rbacCache = mock(RbacCache.class);
        when(authAccountStore.findActiveById(userId)).thenReturn(Optional.of(accountUser(userId, "header_mismatch")));

        withCustomTokenTransport(new RbacStpInterface(Map.of(), Map.of()), config -> {
            String token = StpUtil.createLoginSession(userId.toString());
            SaRequestForMock request = (SaRequestForMock) SaHolder.getRequest();
            request.headerMap = Map.of("Authorization", "Bearer " + token);

            assertNull(StpUtil.getTokenValue());
            AuthRequestAuthenticator authenticator =
                    new AuthRequestAuthenticator(authAccountStore, rbacCache, config, mock(BannedTokenRegistry.class));
            BusinessException ex = assertThrows(BusinessException.class, () -> authenticator.requireActive(false));
            assertEquals(ErrorCode.UNAUTHORIZED, ex.getErrorCode());
            verifyNoInteractions(authAccountStore, rbacCache);
        });
    }

    private static AccountUser accountUser(UUID userId, String username) {
        Instant now = Instant.now();
        return new AccountUser(
                userId,
                username,
                username + "@landfall.test",
                "password-hash",
                username,
                null,
                null,
                UserStatus.NORMAL,
                RBAC_VERSION,
                now,
                now);
    }

    /**
     * 安装与生产一致的全局 Sa-Token 配置，并在 finally 中完整还原所有被替换的静态状态。
     */
    private static void withCustomTokenTransport(StpInterface stpInterface, CustomTokenScenario scenario)
            throws Exception {
        SaTokenConfig originalConfig = SaManager.getConfig();
        SaCreateTokenFunction originalCreateToken = SaStrategy.instance.createToken;
        SaTokenContext originalContext = SaManager.getSaTokenContext();
        StpInterface originalStpInterface = SaManager.getStpInterface();

        SaTokenConfig customConfig =
                new SaTokenConfig().setTokenName(TOKEN_HEADER).setTokenPrefix(TOKEN_PREFIX);
        SaManager.setConfig(customConfig);
        SaStrategy.instance.createToken = (loginId, loginType) -> OpaqueTokenCodec.generate();
        SaManager.setSaTokenContext(new SaTokenContextForThreadLocal());
        SaManager.setStpInterface(stpInterface);
        try {
            SaTokenContextMockUtil.setMockContext(() -> {
                try {
                    scenario.run(customConfig);
                } catch (Exception ex) {
                    throw new IllegalStateException(ex);
                }
            });
        } finally {
            SaManager.setConfig(originalConfig);
            SaStrategy.instance.createToken = originalCreateToken;
            SaManager.setSaTokenContext(originalContext);
            SaManager.setStpInterface(originalStpInterface);
        }
    }

    @FunctionalInterface
    private interface CustomTokenScenario {
        void run(SaTokenConfig config) throws Exception;
    }

    private static final class RbacStpInterface implements StpInterface {

        private final Map<String, List<String>> permissionsByLoginId;
        private final Map<String, List<String>> rolesByLoginId;

        private RbacStpInterface(
                Map<String, List<String>> permissionsByLoginId, Map<String, List<String>> rolesByLoginId) {
            this.permissionsByLoginId = permissionsByLoginId;
            this.rolesByLoginId = rolesByLoginId;
        }

        @Override
        public List<String> getPermissionList(Object loginId, String loginType) {
            return permissionsByLoginId.getOrDefault(String.valueOf(loginId), List.of());
        }

        @Override
        public List<String> getRoleList(Object loginId, String loginType) {
            return rolesByLoginId.getOrDefault(String.valueOf(loginId), List.of());
        }
    }

    private static final class ProtectedEndpoint {

        @SaCheckPermission(REQUIRED_PERMISSION)
        void requiresAdminUserManage() {}
    }
}
