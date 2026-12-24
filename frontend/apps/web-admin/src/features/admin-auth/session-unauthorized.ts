import { AUTH_ERROR_CODES, type ApiError } from "@landfall/shared";
import type { QueryClient } from "@tanstack/vue-query";
import type { Router } from "vue-router";

interface AdminUnauthorizedHandlerInput {
  clearSession: () => void;
  queryClient: QueryClient;
  router: Router;
}

/** 运行期会话失效时同时清理身份与后台数据，再幂等返回登录页。 */
export function handleAdminUnauthorized({
  clearSession,
  queryClient,
  router,
}: AdminUnauthorizedHandlerInput): void {
  clearSession();
  queryClient.clear();

  const currentRoute = router.currentRoute.value;
  if (currentRoute.name === "admin-login") {
    return;
  }
  const shouldPreserveRedirect = currentRoute.path !== "/login" && currentRoute.path !== "/403";
  void router.replace({
    name: "admin-login",
    query: shouldPreserveRedirect ? { redirect: currentRoute.fullPath } : {},
  });
}

/** 后台仅因封禁被踢下线（20004）且当前仍持有会话时走统一清理；普通权限不足或游客登录失败交由页面处理。 */
export function handleAdminForbiddenError(
  error: ApiError,
  token: string | null,
  deps: AdminUnauthorizedHandlerInput,
): void {
  if (error.code === AUTH_ERROR_CODES.ACCOUNT_BANNED && token !== null) {
    handleAdminUnauthorized(deps);
  }
}
