package com.landfall.module.auth.internal.authentication;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.landfall.support.AbstractIntegrationTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 内部转码路由放行语义验证：/api/v1/internal 前缀仅对跨机 media-worker 开放绕过用户会话校验，
 * 前缀相似路径与既有受保护/公开路由鉴权语义保持不变。
 */
@AutoConfigureMockMvc
class InternalRouteAuthIT extends AbstractIntegrationTest {

    private static final String WORKER_TOKEN = "test-worker-token";

    private final MockMvc mockMvc;

    @Autowired
    InternalRouteAuthIT(MockMvc mockMvc) {
        this.mockMvc = mockMvc;
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/v1/internal", "/api/v1/internal/media/transcode-callback"})
    void internalRoutes_bypassUserSessionGateWithOrWithoutAuthorizationHeader(String path) throws Exception {
        // 不带任何头：未被 AuthConfig 拦为 401，直接落到当前无内部控制器的 404
        mockMvc.perform(get(path).header("X-Worker-Token", WORKER_TOKEN)).andExpect(status().isNotFound());
        mockMvc.perform(post(path).header("X-Worker-Token", WORKER_TOKEN)).andExpect(status().isNotFound());
        // 携带失效 Bearer 头：worker 调用方不会自带有效用户 OpaqueToken，同样不得被拦为 401
        mockMvc.perform(get(path)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer forged-token")
                        .header("X-Worker-Token", WORKER_TOKEN))
                .andExpect(status().isNotFound());
        mockMvc.perform(post(path)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer forged-token")
                        .header("X-Worker-Token", WORKER_TOKEN))
                .andExpect(status().isNotFound());
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/v1/internal-probe", "/api/v1/internal-other"})
    void similarPrefixPaths_stillRequireLogin(String path) throws Exception {
        mockMvc.perform(get(path))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(20001));
        mockMvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, "Bearer forged-token"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(20006));
    }

    @Test
    void protectedAndPublicRoutes_keepOriginalAuthSemantics() throws Exception {
        mockMvc.perform(get("/api/v1/auth/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(20001));
        mockMvc.perform(get("/api/v1/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer forged-token"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(20006));
        mockMvc.perform(get("/api/v1/public/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));
    }
}
