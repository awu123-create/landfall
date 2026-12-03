import { login, logout, type LoginReq, type LoginResp } from "@landfall/shared";
import { useMutation, useQueryClient } from "@tanstack/vue-query";
import { useAdminSessionStore } from "@/stores/admin-session";

export const adminAuthKeys = {
  all: ["admin", "auth"] as const,
  me: () => [...adminAuthKeys.all, "me"] as const,
};

export function useAdminLoginMutation() {
  const session = useAdminSessionStore();
  const queryClient = useQueryClient();

  return useMutation({
    mutationFn: (req: LoginReq) => login(req),
    onSuccess: (resp: LoginResp) => {
      session.applySession(resp.token, resp.user);
      queryClient.setQueryData(adminAuthKeys.me(), resp.user);
    },
  });
}

/**
 * 退出登录：无论服务端是否成功响应，都在本地清理令牌与查询缓存，
 * 避免网关抖动让管理员停在「已登录但令牌已失效」的半登录状态。
 */
export function useAdminLogoutMutation() {
  const session = useAdminSessionStore();
  const queryClient = useQueryClient();

  return useMutation({
    mutationFn: () => logout(),
    onSettled: () => {
      session.clearSession();
      queryClient.removeQueries({ queryKey: adminAuthKeys.all });
    },
  });
}
