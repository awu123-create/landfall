package com.landfall.module.admin.internal;

/**
 * 后台治理权限点编码：与 {@code sys_permission} 种子及前端路由守卫共用同一字符串。
 */
final class AdminPermissions {

    /** 作品下架 / 恢复 / 删除。 */
    static final String POST_MANAGE = "admin:post:manage";

    /** 标签改名 / 删除。 */
    static final String TAG_MANAGE = "admin:tag:manage";

    private AdminPermissions() {}
}
