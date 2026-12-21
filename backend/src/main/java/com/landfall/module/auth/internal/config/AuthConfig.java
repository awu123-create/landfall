package com.landfall.module.auth.internal.config;

import cn.dev33.satoken.interceptor.SaInterceptor;
import cn.dev33.satoken.router.SaHttpMethod;
import cn.dev33.satoken.router.SaRouter;
import cn.dev33.satoken.strategy.SaAnnotationStrategy;
import cn.dev33.satoken.strategy.SaStrategy;
import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.module.auth.AuthContext;
import com.landfall.module.auth.AuthenticatedUser;
import com.landfall.module.auth.UserDirectory;
import com.landfall.module.auth.UserRegistrationMetrics;
import com.landfall.module.auth.UserSummary;
import com.landfall.module.auth.UserWriteGuard;
import com.landfall.module.auth.internal.authentication.AuthRequestAuthenticator;
import com.landfall.module.auth.internal.authentication.OpaqueTokenCodec;
import com.landfall.module.auth.internal.authorization.RbacConstants;
import com.landfall.module.auth.internal.identity.SysUserEntity;
import com.landfall.module.auth.internal.identity.SysUserMapper;
import com.landfall.module.auth.internal.identity.UserStatus;
import jakarta.annotation.PostConstruct;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class AuthConfig {

    private static final List<String> ADMIN_PATH_PATTERNS = List.of("/api/v1/admin", "/api/v1/admin/**");
    private static final SaHttpMethod[] POST_METHODS = {SaHttpMethod.POST};
    private static final String SESSION_ATTR = AuthConfig.class.getName() + ".SESSION";

    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    AuthContext authContext() {
        return new AuthContext(AuthConfig::currentUser);
    }

    @Bean
    UserDirectory userDirectory(SysUserMapper sysUserMapper) {
        return new UserDirectory(ids -> sysUserMapper.selectActiveByIds(ids).stream()
                .collect(Collectors.toUnmodifiableMap(
                        SysUserEntity::getId,
                        user -> new UserSummary(
                                user.getId(), user.getNickname(), user.getAvatarUrl(), user.getBio()))));
    }

    @Bean
    UserWriteGuard userWriteGuard(SysUserMapper sysUserMapper) {
        return new UserWriteGuard(
                actorId -> assertActiveActorStatus(sysUserMapper.selectActiveStatusForShare(actorId)),
                (actorId, targetUserId) -> {
                    if (actorId.equals(targetUserId)) {
                        assertActiveActorStatus(sysUserMapper.selectActiveStatusForShare(actorId));
                        return;
                    }
                    Map<UUID, UserStatus> locked =
                            sysUserMapper.selectActiveStatusesForShare(Set.of(actorId, targetUserId)).stream()
                                    .collect(Collectors.toUnmodifiableMap(
                                            SysUserMapper.LockedUserStatusRow::id,
                                            SysUserMapper.LockedUserStatusRow::status));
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
    UserRegistrationMetrics userRegistrationMetrics(SysUserMapper sysUserMapper) {
        return new UserRegistrationMetrics(
                sysUserMapper::countActiveUsers, (fromInclusive, toExclusive, zone) -> sysUserMapper
                        .selectDailyRegistrations(
                                fromInclusive.atOffset(ZoneOffset.UTC),
                                toExclusive.atOffset(ZoneOffset.UTC),
                                zone.getId())
                        .stream()
                        .collect(Collectors.toUnmodifiableMap(
                                SysUserMapper.DailyRegistrationRow::statDate,
                                SysUserMapper.DailyRegistrationRow::count)));
    }

    @PostConstruct
    void configureOpaqueTokenGenerator() {
        SaStrategy.instance.createToken = (loginId, loginType) -> OpaqueTokenCodec.generate();
    }

    public static Optional<AuthenticatedUser> currentUser() {
        return currentSession().map(AuthRequestAuthenticator.AuthenticatedSession::user);
    }

    public static String requireCurrentToken() {
        return currentSession()
                .map(AuthRequestAuthenticator.AuthenticatedSession::token)
                .orElseThrow(() -> new BusinessException(ErrorCode.UNAUTHORIZED));
    }

    private static Optional<AuthRequestAuthenticator.AuthenticatedSession> currentSession() {
        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        if (attributes == null) {
            return Optional.empty();
        }
        Object value = attributes.getAttribute(SESSION_ATTR, RequestAttributes.SCOPE_REQUEST);
        return value instanceof AuthRequestAuthenticator.AuthenticatedSession session
                ? Optional.of(session)
                : Optional.empty();
    }

    private static void setCurrentSession(AuthRequestAuthenticator.AuthenticatedSession session) {
        RequestContextHolder.currentRequestAttributes()
                .setAttribute(SESSION_ATTR, session, RequestAttributes.SCOPE_REQUEST);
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
                    .check(router -> authenticator.resolveOptional().ifPresent(AuthConfig::setCurrentSession))
                    .stop();
            // 跨机 media-worker 携 X-Worker-Token 调用的内部接口绕过用户会话校验；
            // 注意 SaRouter 精确到 /api/v1/internal 前缀，/api/v1/internal-other 等相似路径仍落入下方登录校验。
            SaRouter.match("/api/v1/internal", "/api/v1/internal/**").stop();
            SaRouter.match("/api/v1/**").check(router -> {
                boolean isLogout =
                        SaRouter.isMatchCurrMethod(POST_METHODS) && SaRouter.isMatchCurrURI("/api/v1/auth/logout");
                AuthRequestAuthenticator.AuthenticatedSession session = authenticator.requireActive(!isLogout);
                setCurrentSession(session);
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
