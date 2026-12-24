import {
  AUTH_ERROR_CODES,
  changePassword,
  login,
  logout,
  me,
  register,
  type ApiError,
  type ChangePasswordReq,
  type LoginReq,
  type LoginResp,
  type RegisterReq,
} from "@landfall/shared";
import {
  type QueryClient,
  useIsMutating,
  useMutation,
  useQuery,
  useQueryClient,
} from "@tanstack/vue-query";
import { computed } from "vue";
import { useAuthSessionStore } from "@/stores/auth-session";
import { formatAuthError } from "./validation";

export const authKeys = {
  all: ["auth"] as const,
  me: () => [...authKeys.all, "me"] as const,
};

const CHANGE_PASSWORD_MUTATION_KEY = ["auth", "change-password"] as const;
const PASSWORD_CHANGED_NOTICE = "密码已修改，请使用新密码重新登录";
const ACCOUNT_BANNED_SESSION_NOTICE = "账号已被封禁，解封后可重新登录";

function isAuthRequiredQuery(query: { meta?: Record<string, unknown> }): boolean {
  return query.meta?.requiresAuth === true;
}

function clearAuthenticatedSession(
  authSession: ReturnType<typeof useAuthSessionStore>,
  queryClient: QueryClient,
): void {
  authSession.clearSession();
  void queryClient.cancelQueries();
  queryClient.removeQueries({
    predicate: (query) =>
      query.getObserversCount() === 0 || query.queryKey[0] === "auth" || isAuthRequiredQuery(query),
  });
  void queryClient.resetQueries({
    predicate: (query) =>
      query.queryKey[0] !== "auth" && query.queryKey[0] !== "media" && !isAuthRequiredQuery(query),
  });
}

export function handleUnauthorizedAuthError(
  error: ApiError,
  authSession: ReturnType<typeof useAuthSessionStore>,
  queryClient: QueryClient,
): void {
  if (authSession.token === null && authSession.authNotice === ACCOUNT_BANNED_SESSION_NOTICE) {
    return;
  }
  clearAuthenticatedSession(authSession, queryClient);
  authSession.openAuthDialog("login", formatAuthError(error));
}

export function handleAccountBannedError(
  _error: ApiError,
  authSession: ReturnType<typeof useAuthSessionStore>,
  queryClient: QueryClient,
): void {
  clearAuthenticatedSession(authSession, queryClient);
  authSession.openAuthDialog("login", ACCOUNT_BANNED_SESSION_NOTICE);
}

/** 仅已登录态被服务端以封禁踢下线（20004）时清理会话；游客登录封禁账号交由登录表单自身报错，避免误清公开缓存。 */
export function handleAccountForbiddenError(
  error: ApiError,
  authSession: ReturnType<typeof useAuthSessionStore>,
  queryClient: QueryClient,
): void {
  if (error.code === AUTH_ERROR_CODES.ACCOUNT_BANNED && authSession.token !== null) {
    handleAccountBannedError(error, authSession, queryClient);
  }
}

const CURRENT_USER_STALE_TIME_MS = 60_000;

export function useCurrentUserQuery() {
  const authSession = useAuthSessionStore();

  return useQuery({
    queryKey: authKeys.me(),
    queryFn: ({ signal }) => me({ signal }),
    enabled: computed(() => Boolean(authSession.token)),
    meta: { requiresAuth: true },
    staleTime: CURRENT_USER_STALE_TIME_MS,
  });
}

function applyAuthenticatedSession(
  resp: LoginResp,
  authSession: ReturnType<typeof useAuthSessionStore>,
  queryClient: QueryClient,
): void {
  authSession.setToken(resp.token);
  queryClient.removeQueries({
    predicate: (query) =>
      query.getObserversCount() === 0 &&
      query.queryKey[0] !== "auth" &&
      query.queryKey[0] !== "media",
  });
  void queryClient.resetQueries({
    predicate: (query) => query.queryKey[0] !== "auth" && query.queryKey[0] !== "media",
  });
  queryClient.setQueryData(authKeys.me(), resp.user);
  authSession.closeAuthDialog();
}

export function useLoginMutation() {
  const authSession = useAuthSessionStore();
  const queryClient = useQueryClient();

  return useMutation({
    mutationFn: (req: LoginReq) => login(req),
    onSuccess: (resp) => {
      applyAuthenticatedSession(resp, authSession, queryClient);
    },
  });
}

export function useRegisterMutation() {
  const authSession = useAuthSessionStore();
  const queryClient = useQueryClient();

  return useMutation({
    mutationFn: async (req: RegisterReq): Promise<LoginResp> => {
      await register(req);
      return login({
        account: req.username,
        password: req.password,
      });
    },
    onSuccess: (resp) => {
      applyAuthenticatedSession(resp, authSession, queryClient);
    },
  });
}

export function useIsChangingPassword() {
  const pendingCount = useIsMutating({ mutationKey: CHANGE_PASSWORD_MUTATION_KEY });
  return computed(() => pendingCount.value > 0);
}

export function useChangePasswordMutation() {
  const authSession = useAuthSessionStore();
  const queryClient = useQueryClient();

  return useMutation({
    mutationKey: CHANGE_PASSWORD_MUTATION_KEY,
    mutationFn: (req: ChangePasswordReq) => changePassword(req),
    onMutate: () => ({ submittedToken: authSession.token }),
    onSuccess: (_data, _req, context) => {
      // 若改密在途期间已切到另一有效令牌，忽略过期响应，避免误清当前新会话。
      if (authSession.token !== null && authSession.token !== context?.submittedToken) {
        return;
      }
      clearAuthenticatedSession(authSession, queryClient);
      authSession.openAuthDialog("login", PASSWORD_CHANGED_NOTICE);
    },
  });
}

export function useLogoutMutation() {
  const authSession = useAuthSessionStore();
  const queryClient = useQueryClient();

  return useMutation({
    mutationFn: () => logout(),
    onSettled: () => {
      clearAuthenticatedSession(authSession, queryClient);
    },
  });
}
