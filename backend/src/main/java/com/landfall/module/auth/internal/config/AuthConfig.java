package com.landfall.module.auth.internal.config;

import cn.dev33.satoken.interceptor.SaInterceptor;
import cn.dev33.satoken.router.SaHttpMethod;
import cn.dev33.satoken.router.SaRouter;
import cn.dev33.satoken.strategy.SaAnnotationStrategy;
import cn.dev33.satoken.strategy.SaStrategy;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.module.auth.AuthContext;
import com.landfall.module.auth.UserDirectory;
import com.landfall.module.auth.UserRegistrationMetrics;
import com.landfall.module.auth.UserSummary;
import com.landfall.module.auth.UserWriteGuard;
import com.landfall.module.auth.internal.account.AccountUser;
import com.landfall.module.auth.internal.account.AuthAccountStore;
import com.landfall.module.auth.internal.account.AuthRbacStore;
import com.landfall.module.auth.internal.account.RbacConstants;
import com.landfall.module.auth.internal.account.UserStatus;
import com.landfall.module.auth.internal.authentication.AuthRequestAuthenticator;
import com.landfall.module.auth.internal.authentication.AuthSessionContext;
import com.landfall.module.auth.internal.authentication.OpaqueTokenCodec;
import com.landfall.module.auth.internal.authorization.AuthRbacCache;
import jakarta.annotation.PostConstruct;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class AuthConfig {

    private static final List<String> ADMIN_PATH_PATTERNS = List.of("/api/v1/admin", "/api/v1/admin/**");
    private static final SaHttpMethod[] POST_METHODS = {SaHttpMethod.POST};

    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    AuthContext authContext() {
        return new AuthContext(AuthSessionContext::currentUser);
    }

    @Bean
    UserDirectory userDirectory(AuthAccountStore authAccountStore) {
        return new UserDirectory(ids -> authAccountStore.findActiveByIds(ids).stream()
                .collect(Collectors.toUnmodifiableMap(
                        AccountUser::id,
                        user -> new UserSummary(user.id(), user.nickname(), user.avatarUrl(), user.bio()))));
    }

    @Bean
    UserWriteGuard userWriteGuard(AuthAccountStore authAccountStore) {
        return new UserWriteGuard(
                actorId -> assertActiveActorStatus(authAccountStore.findActiveStatusForShare(actorId)),
                (actorId, targetUserId) -> {
                    if (actorId.equals(targetUserId)) {
                        assertActiveActorStatus(authAccountStore.findActiveStatusForShare(actorId));
                        return;
                    }
                    Map<UUID, UserStatus> locked =
                            authAccountStore.findActiveStatusesForShare(Set.of(actorId, targetUserId));
                    assertActiveActorStatus(locked.get(actorId));
                    if (!locked.containsKey(targetUserId)) {
                        throw new BusinessException(ErrorCode.USER_NOT_FOUND);
                    }
                });
    }

    private static void assertActiveActorStatus(UserStatus status) {
        if (status == null) {
            throw new BusinessException(ErrorCode.SESSION_EXPIRED);
        }
        if (status == UserStatus.BANNED) {
            throw new BusinessException(ErrorCode.ACCOUNT_BANNED);
        }
    }

    @Bean
    UserRegistrationMetrics userRegistrationMetrics(AuthAccountStore authAccountStore) {
        return new UserRegistrationMetrics(
                authAccountStore::countActiveUsers, authAccountStore::countDailyRegistrations);
    }

    @Bean
    AuthRbacCache authRbacCache(
            AuthAccountStore authAccountStore,
            AuthRbacStore authRbacStore,
            StringRedisTemplate stringRedisTemplate,
            ObjectMapper objectMapper,
            AuthContext authContext,
            AuthProperties authProperties) {
        return new AuthRbacCache(
                authAccountStore,
                authRbacStore,
                stringRedisTemplate,
                objectMapper,
                authContext,
                authProperties.permissionCacheTtl());
    }

    @PostConstruct
    void configureOpaqueTokenGenerator() {
        SaStrategy.instance.createToken = (loginId, loginType) -> OpaqueTokenCodec.generate();
    }

    @Configuration
    @ConditionalOnBean(AuthRequestAuthenticator.class)
    static class AuthWebConfig implements WebMvcConfigurer {

        private final AuthRequestAuthenticator authenticator;

        AuthWebConfig(AuthRequestAuthenticator authenticator) {
            this.authenticator = authenticator;
        }

        @Override
        public void addInterceptors(InterceptorRegistry registry) {
            SaInterceptor interceptor = new SaInterceptor(this::authorizeRequest).isAnnotation(false);
            registry.addInterceptor(interceptor).addPathPatterns("/**");
        }

        private void authorizeRequest(Object handler) {
            SaRouter.match("/v3/api-docs", "/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html", "/error")
                    .stop();
            SaRouter.match(SaHttpMethod.POST)
                    .match("/api/v1/auth/register", "/api/v1/auth/login")
                    .stop();
            SaRouter.match(SaHttpMethod.GET)
                    .match("/api/v1/public/**")
                    .check(router -> authenticator.resolveOptional().ifPresent(AuthSessionContext::setCurrentSession))
                    .stop();
            // 跨机 media-worker 携 X-Worker-Token 调用的内部接口绕过用户会话校验；
            // 注意 SaRouter 精确到 /api/v1/internal 前缀，/api/v1/internal-other 等相似路径仍落入下方登录校验。
            SaRouter.match("/api/v1/internal", "/api/v1/internal/**").stop();
            SaRouter.match("/api/v1/**").check(router -> {
                boolean isLogout =
                        SaRouter.isMatchCurrMethod(POST_METHODS) && SaRouter.isMatchCurrURI("/api/v1/auth/logout");
                AuthRequestAuthenticator.AuthenticatedSession session = authenticator.requireActive(!isLogout);
                AuthSessionContext.setCurrentSession(session);
                if (SaRouter.isMatchCurrURI(ADMIN_PATH_PATTERNS)
                        && !session.user().hasPermission(RbacConstants.PERMISSION_ADMIN_ACCESS)) {
                    throw new BusinessException(ErrorCode.ADMIN_ACCESS_DENIED);
                }
                if (handler instanceof HandlerMethod handlerMethod) {
                    SaAnnotationStrategy.instance.checkMethodAnnotation.accept(handlerMethod.getMethod());
                }
            });
        }
    }
}
