/**
 * 管理后台路由准入决策（纯函数，便于单测）。
 *
 * 与后端保持一致：`/api/v1/admin/**` 由 `AuthConfig` 校验 `admin:access`，
 * 各管理接口再按细粒度权限点（`admin:user:manage` 等）校验；
 * 前端守卫只负责把「未登录」「无后台权限」「缺少页面权限」三种情况导到正确页面，
 * 真正的权限兜底仍由服务端裁决。
 */
import { ADMIN_PERMISSIONS, type AdminPermission } from "@/auth/permissions";

export const ADMIN_SECTION_ROUTES = [
  {
    name: "admin-dashboard",
    path: "/dashboard",
    permission: ADMIN_PERMISSIONS.stat,
  },
  { name: "admin-users", path: "/users", permission: ADMIN_PERMISSIONS.user },
  { name: "admin-roles", path: "/roles", permission: ADMIN_PERMISSIONS.role },
  { name: "admin-posts", path: "/posts", permission: ADMIN_PERMISSIONS.post },
  { name: "admin-comments", path: "/comments", permission: ADMIN_PERMISSIONS.comment },
  { name: "admin-audit-queue", path: "/audit-queue", permission: ADMIN_PERMISSIONS.audit },
  { name: "admin-tags", path: "/tags", permission: ADMIN_PERMISSIONS.tag },
  { name: "admin-words", path: "/words", permission: ADMIN_PERMISSIONS.word },
] as const;

export type AdminSectionRoute = (typeof ADMIN_SECTION_ROUTES)[number];
export type AdminSectionRouteName = AdminSectionRoute["name"];
export type AdminRouteName = "admin-login" | "admin-forbidden" | AdminSectionRouteName | string;

export interface AdminRouteGateInput {
  routeName: AdminRouteName | null;
  requiresAdminAccess: boolean;
  requiredPermission: AdminPermission | null;
  isAuthenticated: boolean;
  permissions: readonly string[];
}

export type AdminRouteDecision =
  | { type: "allow" }
  | { type: "redirect"; name: "admin-login" | "admin-forbidden" | AdminSectionRouteName };

export function resolveFirstPermittedAdminRoute(
  permissions: readonly string[],
): AdminSectionRoute | null {
  if (!permissions.includes(ADMIN_PERMISSIONS.access)) {
    return null;
  }
  return ADMIN_SECTION_ROUTES.find((route) => permissions.includes(route.permission)) ?? null;
}

export function decideAdminRouteGate(input: AdminRouteGateInput): AdminRouteDecision {
  const { routeName, requiresAdminAccess, requiredPermission, isAuthenticated, permissions } =
    input;
  const hasAdminAccess = permissions.includes(ADMIN_PERMISSIONS.access);

  if (!isAuthenticated) {
    return routeName === "admin-login"
      ? { type: "allow" }
      : { type: "redirect", name: "admin-login" };
  }

  if (routeName === "admin-login") {
    const firstRoute = resolveFirstPermittedAdminRoute(permissions);
    return { type: "redirect", name: firstRoute?.name ?? "admin-forbidden" };
  }

  if (requiresAdminAccess && !hasAdminAccess) {
    return { type: "redirect", name: "admin-forbidden" };
  }

  if (requiredPermission !== null && !permissions.includes(requiredPermission)) {
    return { type: "redirect", name: "admin-forbidden" };
  }

  return { type: "allow" };
}

/**
 * 登录后仅回跳到当前账号有权访问的已知后台功能页。
 * 站内路径校验防止开放重定向，权限复核防止旧链接把新账号送进 403。
 */
export function resolvePostLoginRedirect(raw: unknown, permissions: readonly string[]): string {
  const fallback = resolveFirstPermittedAdminRoute(permissions)?.path ?? "/403";
  if (typeof raw !== "string") {
    return fallback;
  }
  if (!raw.startsWith("/") || raw.startsWith("//") || raw.includes("\\")) {
    return fallback;
  }
  for (const char of raw) {
    const code = char.charCodeAt(0);
    if (code < 0x20 || code === 0x7f) {
      return fallback;
    }
  }

  const path = raw.split(/[?#]/)[0] ?? "";
  const target = ADMIN_SECTION_ROUTES.find((route) => route.path === path);
  if (
    !target ||
    !permissions.includes(ADMIN_PERMISSIONS.access) ||
    !permissions.includes(target.permission)
  ) {
    return fallback;
  }
  return raw;
}
