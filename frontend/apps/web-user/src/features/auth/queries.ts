import {
  login,
  logout,
  me,
  register,
  type ApiError,
  type LoginReq,
  type LoginResp,
  type RegisterReq,
} from "@landfall/shared";
import { type QueryClient, useMutation, useQuery, useQueryClient } from "@tanstack/vue-query";
import { computed } from "vue";
import { useAuthSessionStore } from "@/stores/auth-session";
import { formatAuthError } from "./validation";

export const authKeys = {
  all: ["auth"] as const,
  me: () => [...authKeys.all, "me"] as const,
};

export function handleUnauthorizedAuthError(
  error: ApiError,
  authSession: ReturnType<typeof useAuthSessionStore>,
  queryClient: QueryClient,
): void {
  authSession.clearSession();
  queryClient.removeQueries({ queryKey: authKeys.all });
  authSession.openAuthDialog("login", formatAuthError(error));
}

const CURRENT_USER_STALE_TIME_MS = 60_000;

export function useCurrentUserQuery() {
  const authSession = useAuthSessionStore();

  return useQuery({
    queryKey: authKeys.me(),
    queryFn: () => me(),
    enabled: computed(() => Boolean(authSession.token)),
    staleTime: CURRENT_USER_STALE_TIME_MS,
  });
}

function applyAuthenticatedSession(
  resp: LoginResp,
  authSession: ReturnType<typeof useAuthSessionStore>,
  queryClient: QueryClient,
): void {
  queryClient.setQueryData(authKeys.me(), resp.user);
  authSession.setToken(resp.token);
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

export function useLogoutMutation() {
  const authSession = useAuthSessionStore();
  const queryClient = useQueryClient();

  return useMutation({
    mutationFn: () => logout(),
    onSuccess: () => {
      authSession.clearSession();
      queryClient.removeQueries({ queryKey: authKeys.all });
    },
  });
}
