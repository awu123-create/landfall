package com.landfall.module.auth.internal.authentication;

import com.landfall.common.api.BusinessException;
import com.landfall.common.api.ErrorCode;
import com.landfall.module.auth.AuthenticatedUser;
import java.util.Optional;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

/**
 * 请求级会话上下文存取：拦截器写入当前认证会话，以静态只读入口供装配层与控制器读取。
 */
public final class AuthSessionContext {

    private static final String SESSION_ATTR = AuthSessionContext.class.getName() + ".SESSION";

    private AuthSessionContext() {}

    public static Optional<AuthenticatedUser> currentUser() {
        return currentSession().map(AuthRequestAuthenticator.AuthenticatedSession::user);
    }

    public static String requireCurrentToken() {
        return currentSession()
                .map(AuthRequestAuthenticator.AuthenticatedSession::token)
                .orElseThrow(() -> new BusinessException(ErrorCode.UNAUTHORIZED));
    }

    public static void setCurrentSession(AuthRequestAuthenticator.AuthenticatedSession session) {
        RequestContextHolder.currentRequestAttributes()
                .setAttribute(SESSION_ATTR, session, RequestAttributes.SCOPE_REQUEST);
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
}
