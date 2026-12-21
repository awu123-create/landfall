package com.landfall.module.auth.internal.config;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.landfall.module.auth.internal.authorization.AuthRbacCache;
import com.landfall.module.auth.internal.authorization.RbacConstants;
import com.landfall.module.auth.internal.authorization.SysRoleEntity;
import com.landfall.module.auth.internal.authorization.SysRoleMapper;
import com.landfall.module.auth.internal.authorization.SysUserRoleEntity;
import com.landfall.module.auth.internal.authorization.SysUserRoleMapper;
import com.landfall.module.auth.internal.identity.SysUserEntity;
import com.landfall.module.auth.internal.identity.SysUserMapper;
import java.util.Locale;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class BootstrapAdminInitializer implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(BootstrapAdminInitializer.class);

    private final AuthProperties authProperties;
    private final SysUserMapper sysUserMapper;
    private final SysRoleMapper sysRoleMapper;
    private final SysUserRoleMapper sysUserRoleMapper;
    private final AuthRbacCache authRbacCache;
    private final PasswordEncoder passwordEncoder;
    private final TransactionTemplate transactionTemplate;

    BootstrapAdminInitializer(
            AuthProperties authProperties,
            SysUserMapper sysUserMapper,
            SysRoleMapper sysRoleMapper,
            SysUserRoleMapper sysUserRoleMapper,
            AuthRbacCache authRbacCache,
            PasswordEncoder passwordEncoder,
            TransactionTemplate transactionTemplate) {
        this.authProperties = authProperties;
        this.sysUserMapper = sysUserMapper;
        this.sysRoleMapper = sysRoleMapper;
        this.sysUserRoleMapper = sysUserRoleMapper;
        this.authRbacCache = authRbacCache;
        this.passwordEncoder = passwordEncoder;
        this.transactionTemplate = transactionTemplate;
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
        if (sysUserRoleMapper.existsActiveAdminBinding()) {
            return;
        }
        // 无活跃超管但用户名或邮箱已被既有活跃普通账号占用：绝不接管普通账号补绑 ROLE_ADMIN，
        // 只提示冲突并让启动继续，由运维在后台人工处置。
        if (!sysUserMapper.selectActiveByUsernameOrEmail(username, email).isEmpty()) {
            log.warn("Bootstrap admin skipped: username or email already used by an active user");
            return;
        }

        UUID adminId;
        try {
            adminId = transactionTemplate.execute(status -> {
                SysUserEntity created = SysUserEntity.newUser(
                        username,
                        email,
                        passwordEncoder.encode(cfg.password()),
                        cfg.nickname().trim());
                sysUserMapper.insert(created);
                bindAdminRoleIfMissing(created.getId());
                return created.getId();
            });
        } catch (DuplicateKeyException ex) {
            // 并发启动撞唯一索引：另一节点已建超管或同名账号，回查命中则幂等让位，不让邮箱冲突炸掉启动。
            if (sysUserRoleMapper.existsActiveAdminBinding()
                    || !sysUserMapper
                            .selectActiveByUsernameOrEmail(username, email)
                            .isEmpty()) {
                log.warn("Bootstrap admin skipped after concurrent initialization conflict: {}", ex.getMessage());
                return;
            }
            throw ex;
        }
        authRbacCache.evict(adminId);
    }

    private boolean bindAdminRoleIfMissing(UUID userId) {
        SysRoleEntity adminRole = sysRoleMapper.selectOne(
                Wrappers.<SysRoleEntity>lambdaQuery().eq(SysRoleEntity::getCode, RbacConstants.ROLE_ADMIN));
        if (adminRole == null) {
            throw new IllegalStateException("Built-in role ROLE_ADMIN is missing");
        }
        Long boundCount = sysUserRoleMapper.selectCount(Wrappers.<SysUserRoleEntity>lambdaQuery()
                .eq(SysUserRoleEntity::getUserId, userId)
                .eq(SysUserRoleEntity::getRoleId, adminRole.getId()));
        if (boundCount == 0L) {
            sysUserRoleMapper.insert(new SysUserRoleEntity(userId, adminRole.getId()));
            return true;
        }
        return false;
    }
}
