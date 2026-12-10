/**
 * 管理后台路由准入决策（纯函数，便于单测）。
 *
 * 与后端保持一致：`/api/v1/admin/**` 由 `AuthConfig` 校验 `admin:access`，
 * 各管理接口再按细粒度权限点（`admin:user:manage` 等）校验；
 * 前端守卫只负责把「未登录」「无后台权限」「缺少页面权限」三种情况导到正确页面，
 * 真正的权限兜底仍由服务端裁决。
 */
import type { AdminPermission } from "@/auth/permissions";

export const DEFAULT_ADMIN_LANDING = "/dashboard";

export type AdminRouteName = "admin-login" | "admin-forbidden" | "admin-dashboard" | string | null;

export interface AdminRouteGateInput {
  routeName: AdminRouteName;
  requiresAdminAccess: boolean;
  requiredPermission: AdminPermission | null;
  isAuthenticated: boolean;
  permissions: readonly string[];
}

export type AdminRouteDecision =
  | { type: "allow" }
  | { type: "redirect"; name: "admin-login" | "admin-forbidden" | "admin-dashboard" };

export function decideAdminRouteGate(input: AdminRouteGateInput): AdminRouteDecision {
  const { routeName, requiresAdminAccess, requiredPermission, isAuthenticated, permissions } =
    input;
  const hasAdminAccess = permissions.includes("admin:access");

  if (!isAuthenticated) {
    return routeName === "admin-login"
      ? { type: "allow" }
      : { type: "redirect", name: "admin-login" };
  }

  if (requiresAdminAccess && !hasAdminAccess) {
    return { type: "redirect", name: "admin-forbidden" };
  }

  if (requiredPermission !== null && !permissions.includes(requiredPermission)) {
    return { type: "redirect", name: "admin-forbidden" };
  }

  if (routeName === "admin-login") {
    return { type: "redirect", name: hasAdminAccess ? "admin-dashboard" : "admin-forbidden" };
  }

  return { type: "allow" };
}

/**
 * 登录后回跳地址必须是站内绝对路径，避免 `?redirect=//evil.example` 一类开放重定向。
 */
export function resolveSafeAdminRedirect(raw: unknown): string {
  if (typeof raw !== "string") {
    return DEFAULT_ADMIN_LANDING;
  }
  if (!raw.startsWith("/") || raw.startsWith("//") || raw.includes("\\")) {
    return DEFAULT_ADMIN_LANDING;
  }
  for (const char of raw) {
    if (char.charCodeAt(0) < 0x20) {
      return DEFAULT_ADMIN_LANDING;
    }
  }
  return raw;
}
