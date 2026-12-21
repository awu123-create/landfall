package com.landfall.module.auth.internal.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.landfall.module.auth.internal.admin.AdminAuthITSupport;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 引导超管初始化器回归：有活跃超管时幂等跳过；无超管但同名/同邮箱账号已被普通用户占用时绝不提权、不崩启动。
 */
@AutoConfigureMockMvc
class BootstrapAdminInitializerIT extends AdminAuthITSupport {

    private final BootstrapAdminInitializer bootstrapAdminInitializer;
    private final AuthProperties authProperties;

    @Autowired
    BootstrapAdminInitializerIT(
            MockMvc mockMvc,
            ObjectMapper objectMapper,
            JdbcTemplate jdbcTemplate,
            BootstrapAdminInitializer bootstrapAdminInitializer,
            AuthProperties authProperties) {
        super(mockMvc, objectMapper, jdbcTemplate);
        this.bootstrapAdminInitializer = bootstrapAdminInitializer;
        this.authProperties = authProperties;
    }

    @Test
    void run_skipsIdempotentlyWhenActiveSuperAdminExists() throws Exception {
        UUID bootstrapAdminId = activeBootstrapAdminId();

        bootstrapAdminInitializer.run(null);

        assertEquals(bootstrapAdminId, activeBootstrapAdminId());
        assertEquals(
                1,
                jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM sys_user WHERE LOWER(username) = 'admin' AND deleted_at IS NULL",
                        Integer.class));
        // 引导密码未被覆盖：默认口令仍可登录
        login("admin", ADMIN_PASSWORD);
    }

    @Test
    void run_doesNotEscalateNormalUserSquattingBootstrapUsername() throws Exception {
        UUID bootstrapAdminId = activeBootstrapAdminId();
        String bootstrapUsername = authProperties.bootstrapAdmin().username();
        jdbcTemplate.update(
                "UPDATE sys_user SET deleted_at = now() WHERE id = ? AND deleted_at IS NULL", bootstrapAdminId);
        UUID squatterId = null;
        try {
            // 软删引导超管后用户名可复用：同名普通账号抢注引导用户名
            squatterId = registerUser(bootstrapUsername, "squatter_" + suffix() + "@landfall.dev", null);

            bootstrapAdminInitializer.run(null);

            // 绝不给普通账号补绑 ROLE_ADMIN，也不新建超管
            assertEquals(0, countRoleBindings(squatterId, "ROLE_ADMIN"));
            assertEquals(
                    1,
                    jdbcTemplate.queryForObject(
                            "SELECT COUNT(*) FROM sys_user WHERE username = ? AND deleted_at IS NULL",
                            Integer.class,
                            bootstrapUsername));
            assertEquals(
                    0,
                    jdbcTemplate.queryForObject(
                            "SELECT COUNT(*) FROM sys_user u WHERE u.deleted_at IS NULL AND EXISTS ("
                                    + " SELECT 1 FROM sys_user_role ur JOIN sys_role r ON r.id = ur.role_id"
                                    + " WHERE ur.user_id = u.id AND r.code = 'ROLE_ADMIN')",
                            Integer.class));
        } finally {
            // 先删占用引导用户名的普通账号再还原超管：否则部分唯一索引拒绝同名人共存
            jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", squatterId);
            restoreBootstrapAdmin(bootstrapAdminId);
        }
    }

    @Test
    void run_doesNotCrashWhenBootstrapEmailOccupiedByOtherUser() throws Exception {
        UUID bootstrapAdminId = activeBootstrapAdminId();
        String bootstrapEmail = authProperties.bootstrapAdmin().email();
        jdbcTemplate.update(
                "UPDATE sys_user SET deleted_at = now() WHERE id = ? AND deleted_at IS NULL", bootstrapAdminId);
        UUID occupantId = registerUser("boot_email_" + suffix(), bootstrapEmail, null);
        try {
            bootstrapAdminInitializer.run(null);

            // 启动不崩：占用者不提权，也不新建超管
            assertEquals(0, countRoleBindings(occupantId, "ROLE_ADMIN"));
            assertEquals(
                    0,
                    jdbcTemplate.queryForObject(
                            "SELECT COUNT(*) FROM sys_user u WHERE u.deleted_at IS NULL AND EXISTS ("
                                    + " SELECT 1 FROM sys_user_role ur JOIN sys_role r ON r.id = ur.role_id"
                                    + " WHERE ur.user_id = u.id AND r.code = 'ROLE_ADMIN')",
                            Integer.class));
        } finally {
            // 占用者持有引导邮箱，必须先删再还原超管，否则邮箱部分唯一索引拒绝共存
            jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", occupantId);
            restoreBootstrapAdmin(bootstrapAdminId);
        }
    }

    private UUID activeBootstrapAdminId() {
        return jdbcTemplate.queryForObject(
                "SELECT id FROM sys_user WHERE LOWER(username) = 'admin' AND deleted_at IS NULL", UUID.class);
    }

    private int countRoleBindings(UUID userId, String roleCode) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM sys_user_role ur JOIN sys_role r ON r.id = ur.role_id"
                        + " WHERE ur.user_id = ? AND r.code = ?",
                Integer.class,
                userId,
                roleCode);
        return count == null ? 0 : count;
    }

    private void restoreBootstrapAdmin(UUID bootstrapAdminId) {
        jdbcTemplate.update("UPDATE sys_user SET deleted_at = NULL WHERE id = ?", bootstrapAdminId);
        assertTrue(
                jdbcTemplate.queryForObject(
                                "SELECT COUNT(*) FROM sys_user_role ur JOIN sys_role r ON r.id = ur.role_id"
                                        + " WHERE ur.user_id = ? AND r.code = 'ROLE_ADMIN'",
                                Integer.class,
                                bootstrapAdminId)
                        > 0,
                "引导超管恢复后必须仍是活跃 ROLE_ADMIN");
    }
}
