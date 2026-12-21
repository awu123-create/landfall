package com.landfall.module.auth.internal.config;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class AuthPropertiesTest {

    @Test
    void validatesPositiveCacheTtlAndConditionalBootstrapAdmin() {
        AuthProperties.BootstrapAdmin disabledBlank = new AuthProperties.BootstrapAdmin(false, "", "", "", "");
        assertTrue(disabledBlank.isCredentialsValidWhenEnabled());
        assertTrue(new AuthProperties(Duration.ofMinutes(30), disabledBlank).isPermissionCacheTtlPositive());
        assertFalse(new AuthProperties(Duration.ZERO, disabledBlank).isPermissionCacheTtlPositive());

        AuthProperties.BootstrapAdmin enabledMissingPassword =
                new AuthProperties.BootstrapAdmin(true, "admin", "admin@landfall.local", "", "管理员");
        assertFalse(enabledMissingPassword.isCredentialsValidWhenEnabled());
    }
}
