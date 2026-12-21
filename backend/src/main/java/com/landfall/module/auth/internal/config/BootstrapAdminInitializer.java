package com.landfall.module.auth.internal.config;

import com.landfall.module.auth.internal.account.AuthAccountStore;
import com.landfall.module.auth.internal.account.RbacCache;
import java.util.Locale;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

@Component
class BootstrapAdminInitializer implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(BootstrapAdminInitializer.class);

    private final AuthProperties authProperties;
    private final AuthAccountStore authAccountStore;
    private final RbacCache rbacCache;
    private final PasswordEncoder passwordEncoder;

    BootstrapAdminInitializer(
            AuthProperties authProperties,
            AuthAccountStore authAccountStore,
            RbacCache rbacCache,
            PasswordEncoder passwordEncoder) {
        this.authProperties = authProperties;
        this.authAccountStore = authAccountStore;
        this.rbacCache = rbacCache;
        this.passwordEncoder = passwordEncoder;
    }

    @Override
    public void run(ApplicationArguments args) {
        AuthProperties.BootstrapAdmin cfg = authProperties.bootstrapAdmin();
        if (!cfg.enabled()) {
            return;
        }

        String username = cfg.username().trim();
        String email = cfg.email().trim().toLowerCase(Locale.ROOT);

        // 库内已有任何活跃超级管理员时幂等跳过：不覆盖密码/昵称，也不改任何账号角色，
        // 防止用低权限配置重跑时把既有超管降级或抢注同引导名的新账号。
        if (authAccountStore.existsActiveAdminBinding()) {
            return;
        }
        // 无活跃超管但用户名或邮箱已被既有活跃普通账号占用：绝不接管普通账号补绑 ROLE_ADMIN，
        // 只提示冲突并让启动继续，由运维在后台人工处置。
        if (!authAccountStore.findActiveByUsernameOrEmail(username, email).isEmpty()) {
            log.warn("Bootstrap admin skipped: username or email already used by an active user");
            return;
        }

        UUID adminId;
        try {
            adminId = authAccountStore.createBootstrapAdmin(
                    username,
                    email,
                    passwordEncoder.encode(cfg.password()),
                    cfg.nickname().trim());
        } catch (DuplicateKeyException ex) {
            // 并发启动撞唯一索引：另一节点已建超管或同名账号，回查命中则幂等让位，不让邮箱冲突炸掉启动。
            if (authAccountStore.existsActiveAdminBinding()
                    || !authAccountStore
                            .findActiveByUsernameOrEmail(username, email)
                            .isEmpty()) {
                log.warn("Bootstrap admin skipped after concurrent initialization conflict: {}", ex.getMessage());
                return;
            }
            throw ex;
        }
        rbacCache.evict(adminId);
    }
}
