package com.landfall.module.auth.internal.authentication;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cn.dev33.satoken.SaManager;
import cn.dev33.satoken.config.SaTokenConfig;
import cn.dev33.satoken.context.SaHolder;
import cn.dev33.satoken.context.SaTokenContext;
import cn.dev33.satoken.context.SaTokenContextForThreadLocal;
import cn.dev33.satoken.context.mock.SaRequestForMock;
import cn.dev33.satoken.context.mock.SaTokenContextMockUtil;
import cn.dev33.satoken.stp.StpLogic;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 免容器单测：在独立 mock 请求上下文中验证自定义 token-name / token-prefix 解析，
 * 不修改共享集成测试上下文中的全局 Sa-Token 配置。
 */
class CustomTokenTransportTest {

    private static final String TOKEN_HEADER = "X-Landfall-Token";
    private static final String TOKEN_PREFIX = "Token";

    @Test
    void customHeaderAndPrefix_resolveConfiguredCredentialInIsolatedRequestContext() {
        String token = OpaqueTokenCodec.generate();
        StpLogic logic = new StpLogic("login")
                .setConfig(new SaTokenConfig().setTokenName(TOKEN_HEADER).setTokenPrefix(TOKEN_PREFIX));

        SaTokenContext originalContext = SaManager.getSaTokenContext();
        SaManager.setSaTokenContext(new SaTokenContextForThreadLocal());
        try {
            SaTokenContextMockUtil.setMockContext(() -> {
                SaRequestForMock request = (SaRequestForMock) SaHolder.getRequest();
                request.headerMap = Map.of(TOKEN_HEADER, TOKEN_PREFIX + " " + token);

                assertEquals(token, logic.getTokenValue());
                assertEquals(TOKEN_PREFIX + " " + token, logic.getTokenValueNotCut());
                assertTrue(OpaqueTokenCodec.isWellFormed(logic.getTokenValue()));

                request.headerMap = Map.of("Authorization", "Bearer " + token);
                assertNull(logic.getTokenValue());
            });
        } finally {
            SaManager.setSaTokenContext(originalContext);
        }
    }
}
