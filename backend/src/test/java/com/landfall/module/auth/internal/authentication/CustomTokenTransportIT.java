package com.landfall.module.auth.internal.authentication;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import cn.dev33.satoken.SaManager;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.landfall.support.AbstractIntegrationTest;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/** 自定义 token-name / token-prefix 下，自定义认证与 @SaCheckPermission 共用同一份 Sa-Token 配置。 */
class CustomTokenTransportIT extends AbstractIntegrationTest {

    private static final String TOKEN_HEADER = "X-Landfall-Token";

    private final MockMvc mockMvc;
    private final ObjectMapper objectMapper;

    @Autowired
    CustomTokenTransportIT(MockMvc mockMvc, ObjectMapper objectMapper) {
        this.mockMvc = mockMvc;
        this.objectMapper = objectMapper;
    }

    @Test
    void customTokenHeaderAndPrefix_authenticateMeAndSatisfySaCheckPermission() throws Exception {
        var config = SaManager.getConfig();
        String originalTokenName = config.getTokenName();
        String originalTokenPrefix = config.getTokenPrefix();
        try {
            config.setTokenName(TOKEN_HEADER);
            config.setTokenPrefix("Token");
            MvcResult login = mockMvc.perform(post("/api/v1/auth/login")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(
                                    Map.of("account", "admin", "password", "Admin123456"))))
                    .andExpect(status().isOk())
                    .andReturn();
            String token = objectMapper
                    .readTree(login.getResponse().getContentAsString())
                    .at("/data/token")
                    .asText();
            String customCredential = "Token " + token;

            mockMvc.perform(get("/api/v1/auth/me").header(TOKEN_HEADER, customCredential))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(0))
                    .andExpect(jsonPath("$.data.userId").isNotEmpty());
            mockMvc.perform(get("/api/v1/admin/roles").header(TOKEN_HEADER, customCredential))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(0));
        } finally {
            config.setTokenName(originalTokenName);
            config.setTokenPrefix(originalTokenPrefix);
        }
    }
}
