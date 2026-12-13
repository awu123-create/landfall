import { AUTH_ERROR_CODES, ApiError } from "@landfall/shared";
import { QueryClient } from "@tanstack/vue-query";
import { createPinia, setActivePinia } from "pinia";
import { beforeEach, describe, expect, it } from "vitest";
import { USER_TOKEN_STORAGE_KEY, useAuthSessionStore } from "@/stores/auth-session";
import { authKeys, handleUnauthorizedAuthError } from "../queries";
import { createAuthUser } from "./fixtures";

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

  it("clears token and private business caches, then opens login dialog on 401 session expiry", () => {
    const store = useAuthSessionStore();
    store.setToken("stale-token");

    const queryClient = new QueryClient();
    queryClient.setQueryData(authKeys.me(), createAuthUser());
    queryClient.setQueryData(["feed", "list"], [{ postId: "post-1" }]);
    queryClient.setQueryData(["interaction", "collections"], [{ postId: "post-1" }]);
    queryClient.setQueryData(["social", "profile"], [{ userId: "user-1" }]);
    queryClient.setQueryData(["post-editor", "draft"], [{ postId: "post-1" }]);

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
    expect(queryClient.getQueryData(["feed", "list"])).toBeUndefined();
    expect(queryClient.getQueryData(["interaction", "collections"])).toBeUndefined();
    expect(queryClient.getQueryData(["social", "profile"])).toBeUndefined();
    expect(queryClient.getQueryData(["post-editor", "draft"])).toBeUndefined();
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
