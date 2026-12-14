/** 后台权限点编码：与后端 `sys_permission` 种子和路由守卫共用同一字符串。 */
export const ADMIN_PERMISSIONS = {
  access: "admin:access",
  user: "admin:user:manage",
  role: "admin:role:manage",
  post: "admin:post:manage",
  comment: "admin:comment:manage",
  audit: "admin:audit:review",
  tag: "admin:tag:manage",
  word: "admin:word:manage",
  stat: "admin:stat:view",
} as const;

export type AdminPermission = (typeof ADMIN_PERMISSIONS)[keyof typeof ADMIN_PERMISSIONS];

/** 后台准入权限点，与后端 `AuthConfig.ADMIN_ACCESS_PERMISSION` 保持一致。 */
export const ADMIN_ACCESS_PERMISSION: AdminPermission = ADMIN_PERMISSIONS.access;
