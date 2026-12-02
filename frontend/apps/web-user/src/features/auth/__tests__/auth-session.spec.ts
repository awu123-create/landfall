import { AUTH_ERROR_CODES, ApiError, type AuthUserResp } from "@landfall/shared";
import { QueryClient } from "@tanstack/vue-query";
import { createPinia, setActivePinia } from "pinia";
import { beforeEach, describe, expect, it } from "vitest";
import { USER_TOKEN_STORAGE_KEY, useAuthSessionStore } from "@/stores/auth-session";
import { authKeys, handleUnauthorizedAuthError } from "../queries";

function createUser(overrides: Partial<AuthUserResp> = {}): AuthUserResp {
  return {
    userId: "019ac0d6-d400-7000-8000-000000000011",
    username: "session_user",
    email: "session@landfall.local",
    nickname: "见屿用户",
    bio: "",
    status: "NORMAL",
    roles: ["ROLE_USER"],
    permissions: [],
    ...overrides,
  };
}

describe("auth session store and unauthorized handling", () => {
  beforeEach(() => {
    window.localStorage.clear();
    setActivePinia(createPinia());
  });

  it("persists token via setToken and resets cleanly via clearSession", () => {
    const store = useAuthSessionStore();
    expect(store.token).toBeNull();

    store.setToken("opaque-token-001");
    expect(store.token).toBe("opaque-token-001");
    expect(window.localStorage.getItem(USER_TOKEN_STORAGE_KEY)).toBe("opaque-token-001");

    store.clearSession();
    expect(store.token).toBeNull();
    expect(window.localStorage.getItem(USER_TOKEN_STORAGE_KEY)).toBeNull();
  });

  it("manages auth dialog open mode and notice cleanly", () => {
    const store = useAuthSessionStore();
    expect(store.isAuthDialogOpen).toBe(false);
    expect(store.authDialogMode).toBe("login");

    store.openAuthDialog("register", "请注册新账号");
    expect(store.isAuthDialogOpen).toBe(true);
    expect(store.authDialogMode).toBe("register");
    expect(store.authNotice).toBe("请注册新账号");

    store.setAuthDialogMode("login");
    expect(store.authDialogMode).toBe("login");
    expect(store.authNotice).toBeNull();

    store.closeAuthDialog();
    expect(store.isAuthDialogOpen).toBe(false);
    expect(store.authNotice).toBeNull();
  });

  it("clears token, purges auth query cache, and opens login dialog on 401 session expiry", () => {
    const store = useAuthSessionStore();
    store.setToken("stale-token");

    const queryClient = new QueryClient();
    queryClient.setQueryData(authKeys.me(), createUser());

    handleUnauthorizedAuthError(
      new ApiError({
        code: AUTH_ERROR_CODES.SESSION_EXPIRED,
        message: "expired",
        httpStatus: 401,
      }),
      store,
      queryClient,
    );

    expect(store.token).toBeNull();
    expect(queryClient.getQueryData(authKeys.me())).toBeUndefined();
    expect(store.isAuthDialogOpen).toBe(true);
    expect(store.authDialogMode).toBe("login");
    expect(store.authNotice).toContain("失效");
  });

  it("opens login prompt with unauthorized notice on 20001", () => {
    const store = useAuthSessionStore();
    const queryClient = new QueryClient();

    handleUnauthorizedAuthError(
      new ApiError({
        code: AUTH_ERROR_CODES.UNAUTHORIZED,
        message: "unauthorized",
        httpStatus: 401,
      }),
      store,
      queryClient,
    );

    expect(store.isAuthDialogOpen).toBe(true);
    expect(store.authDialogMode).toBe("login");
    expect(store.authNotice).toContain("登录");
  });
});
