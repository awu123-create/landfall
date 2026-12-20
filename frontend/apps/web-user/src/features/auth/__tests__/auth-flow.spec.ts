import { AUTH_ERROR_CODES, ApiError, type AuthUserResp, type LoginResp } from "@landfall/shared";
import {
  getLoginMockHandler,
  getLogoutMockHandler,
  getMeMockHandler,
  getRegisterMockHandler,
  mockError,
  useMockHandlers,
} from "@landfall/shared/mocks";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { cleanup, fireEvent, render, waitFor } from "@testing-library/vue";
import { http } from "msw";
import { createPinia } from "pinia";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { defineComponent } from "vue";
import { createMemoryHistory, createRouter, type Router } from "vue-router";
import { USER_TOKEN_STORAGE_KEY, useAuthSessionStore } from "@/stores/auth-session";
import { AuthAccountMenu, AuthDialog, handleUnauthorizedAuthError } from "../index";
import { USER_AUTH_ERROR_CODES } from "../validation";
import { createAuthUser } from "./fixtures";

const { loginMock, registerMock, meMock, logoutMock } = vi.hoisted(() => ({
  loginMock: vi.fn(),
  registerMock: vi.fn(),
  meMock: vi.fn(),
  logoutMock: vi.fn(),
}));

function renderAuthHarness(router?: Router) {
  const pinia = createPinia();
  const queryClient = new QueryClient({
    defaultOptions: {
      queries: { retry: false },
      mutations: { retry: false },
    },
  });

  const Harness = defineComponent({
    components: { AuthAccountMenu, AuthDialog },
    template: `
      <div>
        <AuthAccountMenu />
        <AuthDialog />
      </div>
    `,
  });

  const rendered = render(Harness, {
    global: {
      plugins: [pinia, [VueQueryPlugin, { queryClient }], ...(router ? [router] : [])],
    },
  });

  return {
    ...rendered,
    pinia,
    queryClient,
  };
}

describe("user auth dialog and account menu flow", () => {
  beforeEach(() => {
    window.localStorage.clear();
    vi.clearAllMocks();
    useMockHandlers(
      getLoginMockHandler(async ({ request }) => loginMock(await request.json())),
      getRegisterMockHandler(async ({ request }) => registerMock(await request.json())),
      getMeMockHandler(() => meMock()),
      getLogoutMockHandler(() => logoutMock()),
    );
  });

  afterEach(() => {
    cleanup();
  });

  it("logs in from dialog, persists token, closes dialog, and shows user info", async () => {
    const user = createAuthUser();
    const loginResp: LoginResp = { token: "tok-login-1", user };
    loginMock.mockResolvedValueOnce(loginResp);

    const { getByRole, findByRole, getByLabelText, findByText, queryByRole } = renderAuthHarness();

    await fireEvent.click(getByRole("button", { name: "登录" }));
    await findByRole("dialog");

    await fireEvent.update(getByLabelText("用户名或邮箱"), " asuka_dev ");
    await fireEvent.update(getByLabelText("密码"), "Password123");
    await fireEvent.click(getByRole("button", { name: "立即登录" }));

    await waitFor(() => {
      expect(loginMock).toHaveBeenCalledWith({
        account: "asuka_dev",
        password: "Password123", // pragma: allowlist secret
      });
    });

    await waitFor(() => {
      expect(queryByRole("dialog")).toBeNull();
    });
    expect(window.localStorage.getItem(USER_TOKEN_STORAGE_KEY)).toBe("tok-login-1");
    expect(await findByText("见屿创作者")).toBeTruthy();
    expect(getByRole("button", { name: "退出登录" })).toBeTruthy();
    expect(meMock).not.toHaveBeenCalled();
  });

  it("chains register and auto-login inside one mutation and disables submit while pending", async () => {
    const user = createAuthUser({ username: "new_creator", nickname: "岛屿旅人" });
    let resolveRegister: ((value: AuthUserResp) => void) | undefined;
    registerMock.mockImplementationOnce(
      () =>
        new Promise<AuthUserResp>((resolve) => {
          resolveRegister = resolve;
        }),
    );
    loginMock.mockResolvedValueOnce({ token: "tok-register-2", user } satisfies LoginResp);

    const { getByRole, findByRole, getByLabelText, findByText, queryByRole } = renderAuthHarness();

    await fireEvent.click(getByRole("button", { name: "注册" }));
    await findByRole("dialog");

    await fireEvent.update(getByLabelText("用户名"), "new_creator");
    await fireEvent.update(getByLabelText("邮箱"), "creator@landfall.local");
    await fireEvent.update(getByLabelText("昵称（选填）"), "岛屿旅人");
    await fireEvent.update(getByLabelText("密码"), "Password123");
    await fireEvent.update(getByLabelText("确认密码"), "Password123");

    const submitButton = getByRole("button", { name: "注册并登录" });
    await fireEvent.click(submitButton);

    await waitFor(() => {
      expect(registerMock).toHaveBeenCalledWith({
        username: "new_creator",
        email: "creator@landfall.local",
        password: "Password123", // pragma: allowlist secret
        nickname: "岛屿旅人",
      });
    });
    expect(submitButton.hasAttribute("disabled")).toBe(true);

    resolveRegister?.(user);

    await waitFor(() => {
      expect(loginMock).toHaveBeenCalledWith({
        account: "new_creator",
        password: "Password123", // pragma: allowlist secret
      });
    });
    await waitFor(() => {
      expect(queryByRole("dialog")).toBeNull();
    });
    expect(window.localStorage.getItem(USER_TOKEN_STORAGE_KEY)).toBe("tok-register-2");
    expect(await findByText("岛屿旅人")).toBeTruthy();
  });

  it("switches between login and register tabs inside an open dialog and reacts to 401 mode reset", async () => {
    const { getByRole, findByRole, findByText, queryByLabelText, pinia, queryClient } =
      renderAuthHarness();

    await fireEvent.click(getByRole("button", { name: "登录" }));
    await findByRole("dialog");

    await fireEvent.click(getByRole("tab", { name: "注册新账号" }));
    expect(queryByLabelText("确认密码")).toBeTruthy();

    const authSession = useAuthSessionStore(pinia);
    handleUnauthorizedAuthError(
      new ApiError({
        code: AUTH_ERROR_CODES.SESSION_EXPIRED,
        message: "expired",
        httpStatus: 401,
      }),
      authSession,
      queryClient,
    );

    expect(await findByText("登录会话已失效，请重新登录")).toBeTruthy();
    expect(queryByLabelText("用户名或邮箱")).toBeTruthy();
  });

  it("displays mapped business error and resets draft naturally when closed and reopened", async () => {
    useMockHandlers(
      http.post("*/api/v1/auth/login", () =>
        mockError(400, USER_AUTH_ERROR_CODES.INVALID_CREDENTIALS, "bad credentials"),
      ),
    );

    const { getByRole, findByRole, getByLabelText, findByText, queryByRole, queryByText } =
      renderAuthHarness();

    await fireEvent.click(getByRole("button", { name: "登录" }));
    await findByRole("dialog");

    await fireEvent.update(getByLabelText("用户名或邮箱"), "wrong_user");
    await fireEvent.update(getByLabelText("密码"), "WrongPass123");
    await fireEvent.click(getByRole("button", { name: "立即登录" }));

    expect(await findByText("账号或密码错误，请检查后重试")).toBeTruthy();

    await fireEvent.click(getByRole("button", { name: "关闭弹窗" }));
    await waitFor(() => {
      expect(queryByRole("dialog")).toBeNull();
    });

    await fireEvent.click(getByRole("button", { name: "登录" }));
    await findByRole("dialog");

    expect((getByLabelText("用户名或邮箱") as HTMLInputElement).value).toBe("");
    expect((getByLabelText("密码") as HTMLInputElement).value).toBe("");
    expect(queryByText("账号或密码错误，请检查后重试")).toBeNull();
  });

  it("restores signed-in session from persisted token via /me and logs out cleanly", async () => {
    window.localStorage.setItem(USER_TOKEN_STORAGE_KEY, "persisted-token");
    meMock.mockResolvedValueOnce(createAuthUser({ nickname: "老朋友" }));
    logoutMock.mockResolvedValueOnce(undefined);

    const { findByText, getByRole, findByRole } = renderAuthHarness();

    expect(await findByText("老朋友")).toBeTruthy();
    expect(meMock).toHaveBeenCalledTimes(1);

    await fireEvent.click(getByRole("button", { name: "退出登录" }));

    await waitFor(() => {
      expect(logoutMock).toHaveBeenCalledTimes(1);
    });
    expect(await findByRole("button", { name: "登录" })).toBeTruthy();
    expect(window.localStorage.getItem(USER_TOKEN_STORAGE_KEY)).toBeNull();
  });

  it("blocks invalid register submission on the client before calling register API", async () => {
    const { getByRole, findByRole, getByLabelText, findByText } = renderAuthHarness();

    await fireEvent.click(getByRole("button", { name: "注册" }));
    await findByRole("dialog");

    await fireEvent.update(getByLabelText("用户名"), "ab");
    await fireEvent.update(getByLabelText("邮箱"), "not-an-email");
    await fireEvent.update(getByLabelText("密码"), "12345");
    await fireEvent.update(getByLabelText("确认密码"), "54321");
    await fireEvent.click(getByRole("button", { name: "注册并登录" }));

    expect(await findByText("用户名需为 3~32 位字母、数字或下划线")).toBeTruthy();
    expect(await findByText("请输入正确的邮箱地址")).toBeTruthy();
    expect(await findByText("两次输入的密码不一致")).toBeTruthy();
    expect(registerMock).not.toHaveBeenCalled();
  });

  it("切换账号时清除前任业务缓存并保留媒体配置", async () => {
    window.localStorage.setItem(USER_TOKEN_STORAGE_KEY, "tok-old-account");
    meMock.mockResolvedValueOnce(createAuthUser({ nickname: "旧账号" }));
    const nextUser = createAuthUser({ username: "new_account", nickname: "新账号" });
    loginMock.mockResolvedValueOnce({
      token: "tok-new-account",
      user: nextUser,
    } satisfies LoginResp);
    const { findByText, findByRole, getByRole, getByLabelText, pinia, queryClient } =
      renderAuthHarness();
    expect(await findByText("旧账号")).toBeTruthy();
    queryClient.setQueryData(["feed", "list"], [{ postId: "post-1" }]);
    queryClient.setQueryData(["interaction", "collections"], [{ postId: "post-1" }]);
    queryClient.setQueryData(["social", "profile"], [{ userId: "old-user" }]);
    queryClient.setQueryData(["post-editor", "draft"], [{ postId: "post-1" }]);
    queryClient.setQueryData(["media", "limits"], { maxImagesPerPost: 9 });

    useAuthSessionStore(pinia).openAuthDialog("login");
    await findByRole("dialog");
    await fireEvent.update(getByLabelText("用户名或邮箱"), "new_account");
    await fireEvent.update(getByLabelText("密码"), "Password123");
    await fireEvent.click(getByRole("button", { name: "立即登录" }));

    expect(await findByText("新账号")).toBeTruthy();
    expect(queryClient.getQueryData(["feed", "list"])).toBeUndefined();
    expect(queryClient.getQueryData(["interaction", "collections"])).toBeUndefined();
    expect(queryClient.getQueryData(["social", "profile"])).toBeUndefined();
    expect(queryClient.getQueryData(["post-editor", "draft"])).toBeUndefined();
    expect(queryClient.getQueryData(["media", "limits"])).toEqual({ maxImagesPerPost: 9 });
  });

  it.each(["/collections", "/posts/post-1/edit"])(
    "登出接口失败仍在受限路由 %s 完成本地退出并回发现页",
    async (path) => {
      window.localStorage.setItem(USER_TOKEN_STORAGE_KEY, "tok-logout-error");
      meMock.mockResolvedValueOnce(createAuthUser({ nickname: "待退出用户" }));
      useMockHandlers(
        http.post("*/api/v1/auth/logout", () => {
          logoutMock();
          return mockError(500, 50000, "offline");
        }),
      );
      const router = createRouter({
        history: createMemoryHistory(),
        routes: [
          { path: "/", name: "discover", component: { template: "<div />" } },
          { path: "/collections", name: "collections", component: { template: "<div />" } },
          { path: "/posts/:postId/edit", name: "post-edit", component: { template: "<div />" } },
        ],
      });
      await router.push(path);
      await router.isReady();
      const { findByText, getByRole, findByRole, queryClient } = renderAuthHarness(router);
      expect(await findByText("待退出用户")).toBeTruthy();
      queryClient.setQueryData(["feed", "list"], [{ postId: "post-1" }]);
      queryClient.setQueryData(["interaction", "collections"], [{ postId: "post-1" }]);
      queryClient.setQueryData(["social", "profile"], [{ userId: "user-1" }]);
      queryClient.setQueryData(["post-editor", "draft"], [{ postId: "post-1" }]);

      await fireEvent.click(getByRole("button", { name: "退出登录" }));

      await waitFor(() => expect(router.currentRoute.value.name).toBe("discover"));
      expect(await findByRole("button", { name: "登录" })).toBeTruthy();
      expect(window.localStorage.getItem(USER_TOKEN_STORAGE_KEY)).toBeNull();
      expect(queryClient.getQueryData(["feed", "list"])).toBeUndefined();
      expect(queryClient.getQueryData(["interaction", "collections"])).toBeUndefined();
      expect(queryClient.getQueryData(["social", "profile"])).toBeUndefined();
      expect(queryClient.getQueryData(["post-editor", "draft"])).toBeUndefined();
    },
  );
});
