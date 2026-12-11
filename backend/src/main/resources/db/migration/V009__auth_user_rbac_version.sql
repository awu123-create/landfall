-- 为 sys_user 增加单调递增 RBAC 权限快照版本号，消除撤权后并发慢请求将过期权限回填 Redis 的一致性窗口。

ALTER TABLE sys_user
    ADD COLUMN rbac_version BIGINT NOT NULL DEFAULT 1,
    ADD CONSTRAINT chk_sys_user_rbac_version_positive CHECK (rbac_version >= 1);
