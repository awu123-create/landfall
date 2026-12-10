package com.landfall.module.auth.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

class AdminUserHelperTest {

    @Test
    void generateTemporaryPassword_repeatedRuns_meetLengthCharsetAndComplexity() {
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 20; i++) {
            String password = AdminUserService.generateTemporaryPassword();
            assertEquals(12, password.length());
            assertTrue(password.matches("[A-Za-z0-9]{12}"));
            assertTrue(password.chars().anyMatch(Character::isUpperCase));
            assertTrue(password.chars().anyMatch(Character::isLowerCase));
            assertTrue(password.chars().anyMatch(Character::isDigit));
            seen.add(password);
        }
        assertTrue(seen.size() > 1, "20 次生成不应全部落在同一结果上");
    }
}
