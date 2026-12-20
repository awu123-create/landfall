import { AUTH_ERROR_CODES, ApiError, type LoginResp } from "@landfall/shared";
import {
  getChangePasswordMockHandler,
  getLoginMockHandler,
  getLogoutMockHandler,
  getMeMockHandler,
  mockError,
  useMockHandlers,
} from "@landfall/shared/mocks";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { cleanup, fireEvent, render, waitFor, within } from "@testing-library/vue";
import { http } from "msw";
import { createPinia } from "pinia";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { defineComponent } from "vue";
import { USER_TOKEN_STORAGE_KEY, useAuthSessionStore } from "@/stores/auth-session";
import { AuthAccountMenu, AuthDialog, handleUnauthorizedAuthError } from "../index";
import { authKeys } from "../queries";
import { USER_AUTH_ERROR_CODES } from "../validation";
import { createAuthUser } from "./fixtures";

const RELOGIN_NOTICE = "密码已修改，请使用新密码重新登录";

const { changePasswordMock, loginMock, logoutMock, meMock } = vi.hoisted(() => ({
  changePasswordMock: vi.fn(),
  loginMock: vi.fn(),
  logoutMock: vi.fn(),
  meMock: vi.fn(),
}));

function renderAuthHarness(isAuthenticated = true) {
  const pinia = createPinia();
  const queryClient = new QueryClient({
    defaultOptions: {
      queries: { retry: false },
      mutations: { retry: false },
    },
  });
  const authSession = useAuthSessionStore(pinia);
  const user = createAuthUser({
    userId: "019ac0d6-d400-7000-8000-000000000012",
    username: "password_owner",
    email: "password.owner@example.com",
    nickname: "改密用户",
  });

  if (isAuthenticated) {
    authSession.setToken("tok-before-password-change");
    queryClient.setQueryData(authKeys.me(), user);
  }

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
      plugins: [pinia, [VueQueryPlugin, { queryClient }]],
    },
  });

  return {
    ...rendered,
    authSession,
    queryClient,
    user,
  };
}

async function openChangePasswordDialog(harness: ReturnType<typeof renderAuthHarness>) {
  await fireEvent.click(harness.getByRole("button", { name: "修改密码" }));
  return harness.findByRole("dialog", { name: "修改密码" });
}

async function fillChangePasswordForm(
  harness: ReturnType<typeof renderAuthHarness>,
  values: { oldPassword?: string; newPassword?: string; confirmNewPassword?: string },
) {
  if (values.oldPassword !== undefined) {
    await fireEvent.update(harness.getByLabelText("原密码"), values.oldPassword);
  }
  if (values.newPassword !== undefined) {
    await fireEvent.update(harness.getByLabelText("新密码"), values.newPassword);
  }
  if (values.confirmNewPassword !== undefined) {
    await fireEvent.update(harness.getByLabelText("确认新密码"), values.confirmNewPassword);
  }
}

describe("user change password flow", () => {
  beforeEach(() => {
    window.localStorage.clear();
    vi.clearAllMocks();
    useMockHandlers(
      getChangePasswordMockHandler(async ({ request }) => changePasswordMock(await request.json())),
      getLoginMockHandler(async ({ request }) => loginMock(await request.json())),
      getLogoutMockHandler(() => logoutMock()),
      getMeMockHandler(() => meMock()),
    );
  });

  afterEach(() => {
    cleanup();
  });

  it("does not show the change password action to guests", () => {
    const { queryByRole } = renderAuthHarness(false);

    expect(queryByRole("button", { name: "修改密码" })).toBeNull();
  });

  it("blocks invalid passwords on the client without calling the API", async () => {
    const harness = renderAuthHarness();
    const { getByRole, findByText } = harness;
    await openChangePasswordDialog(harness);

    await fillChangePasswordForm(harness, {
      newPassword: "short", // pragma: allowlist secret
      confirmNewPassword: "different", // pragma: allowlist secret
    });
    await fireEvent.click(getByRole("button", { name: "确认修改" }));

    expect(await findByText("请输入原密码")).toBeTruthy();
    expect(await findByText("新密码长度需在 8~64 位之间")).toBeTruthy();
    expect(await findByText("两次输入的新密码不一致")).toBeTruthy();

    await fillChangePasswordForm(harness, {
      oldPassword: "SamePassword123", // pragma: allowlist secret
      newPassword: "SamePassword123", // pragma: allowlist secret
      confirmNewPassword: "SamePassword123", // pragma: allowlist secret
    });
    await fireEvent.click(getByRole("button", { name: "确认修改" }));

    expect(await findByText("新密码不能与原密码相同")).toBeTruthy();
    expect(changePasswordMock).not.toHaveBeenCalled();
  });

  it("disables actions and ignores repeated click and Enter submission while pending", async () => {
    let resolveChangePassword: (() => void) | undefined;
    changePasswordMock.mockImplementationOnce(
      () =>
        new Promise<void>((resolve) => {
          resolveChangePassword = () => resolve();
        }),
    );
    const harness = renderAuthHarness();
    const { getByLabelText, getByRole, findByRole, findByText } = harness;
    await openChangePasswordDialog(harness);

    await fillChangePasswordForm(harness, {
      oldPassword: "OldPassword123", // pragma: allowlist secret
      newPassword: "NewPassword456", // pragma: allowlist secret
      confirmNewPassword: "NewPassword456", // pragma: allowlist secret
    });
    await fireEvent.click(getByRole("button", { name: "确认修改" }));

    const pendingButton = await findByRole("button", { name: "修改中..." });
    await waitFor(() => expect(changePasswordMock).toHaveBeenCalledTimes(1));
    expect(pendingButton.hasAttribute("disabled")).toBe(true);
    expect(getByRole("button", { name: "取消" }).hasAttribute("disabled")).toBe(true);

    await fireEvent.click(pendingButton);
    const oldPasswordInput = getByLabelText("原密码") as HTMLInputElement;
    if (!oldPasswordInput.form) throw new Error("原密码输入框未挂载到表单");
    await fireEvent.submit(oldPasswordInput.form);
    expect(changePasswordMock).toHaveBeenCalledTimes(1);

    resolveChangePassword?.();
    expect(await findByText(RELOGIN_NOTICE)).toBeTruthy();
  });

  it("keeps menu actions disabled and still finishes cleanup when closed while pending", async () => {
    let resolveChangePassword: (() => void) | undefined;
    changePasswordMock.mockImplementationOnce(
      () =>
        new Promise<void>((resolve) => {
          resolveChangePassword = () => resolve();
        }),
    );
    const harness = renderAuthHarness();
    const { getByRole, findByRole, queryByRole, queryClient } = harness;
    queryClient.setQueryData(["feed", "list"], [{ postId: "post-1" }]);
    const dialog = await openChangePasswordDialog(harness);

    await fillChangePasswordForm(harness, {
      oldPassword: "OldPassword123", // pragma: allowlist secret
      newPassword: "NewPassword456", // pragma: allowlist secret
      confirmNewPassword: "NewPassword456", // pragma: allowlist secret
    });
    await fireEvent.click(getByRole("button", { name: "确认修改" }));
    await findByRole("button", { name: "修改中..." });
    await waitFor(() => expect(changePasswordMock).toHaveBeenCalledTimes(1));

    await fireEvent.click(within(dialog).getByRole("button", { name: "关闭弹窗" }));
    await waitFor(() => {
      expect(queryByRole("dialog", { name: "修改密码" })).toBeNull();
    });

    // 关闭弹窗后在途改密仍锁定账号菜单按钮，避免重复开启改密或并发退出。
    expect(getByRole("button", { name: "修改密码" }).hasAttribute("disabled")).toBe(true);
    expect(getByRole("button", { name: "退出登录" }).hasAttribute("disabled")).toBe(true);

    resolveChangePassword?.();

    await waitFor(() => {
      expect(window.localStorage.getItem(USER_TOKEN_STORAGE_KEY)).toBeNull();
      expect(queryClient.getQueryData(authKeys.me())).toBeUndefined();
    });
    expect(queryClient.getQueryData(["feed", "list"])).toBeUndefined();
    expect(await findByRole("dialog", { name: "登录见屿" })).toBeTruthy();
    expect(harness.getByText(RELOGIN_NOTICE)).toBeTruthy();
  });

  it("ignores a stale password-change resolution if the active token already switched", async () => {
    let resolveChangePassword: (() => void) | undefined;
    changePasswordMock.mockImplementationOnce(
      () =>
        new Promise<void>((resolve) => {
          resolveChangePassword = () => resolve();
        }),
    );
    const harness = renderAuthHarness();
    const { authSession, getByRole, findByRole, queryByRole, queryClient } = harness;
    const dialog = await openChangePasswordDialog(harness);

    await fillChangePasswordForm(harness, {
      oldPassword: "OldPassword123", // pragma: allowlist secret
      newPassword: "NewPassword456", // pragma: allowlist secret
      confirmNewPassword: "NewPassword456", // pragma: allowlist secret
    });
    await fireEvent.click(getByRole("button", { name: "确认修改" }));
    await findByRole("button", { name: "修改中..." });
    await waitFor(() => expect(changePasswordMock).toHaveBeenCalledTimes(1));
    await fireEvent.click(within(dialog).getByRole("button", { name: "关闭弹窗" }));

    const nextUser = createAuthUser({ username: "another_user", nickname: "另一账号" });
    authSession.setToken("tok-switched-account");
    queryClient.setQueryData(authKeys.me(), nextUser);

    resolveChangePassword?.();

    await waitFor(() => {
      expect(getByRole("button", { name: "修改密码" }).hasAttribute("disabled")).toBe(false);
    });
    expect(window.localStorage.getItem(USER_TOKEN_STORAGE_KEY)).toBe("tok-switched-account");
    expect(queryClient.getQueryData(authKeys.me())).toEqual(nextUser);
    expect(queryByRole("dialog", { name: "登录见屿" })).toBeNull();
  });

  it("shows the mapped 20104 error without clearing the session or opening login", async () => {
    useMockHandlers(
      http.put("*/api/v1/auth/password", () =>
        mockError(400, USER_AUTH_ERROR_CODES.INVALID_OLD_PASSWORD, "raw"),
      ),
    );
    const harness = renderAuthHarness();
    const { getByRole, findByRole, queryByRole, queryClient, user } = harness;
    await openChangePasswordDialog(harness);

    await fillChangePasswordForm(harness, {
      oldPassword: "WrongPassword123", // pragma: allowlist secret
      newPassword: "NewPassword456", // pragma: allowlist secret
      confirmNewPassword: "NewPassword456", // pragma: allowlist secret
    });
    await fireEvent.click(getByRole("button", { name: "确认修改" }));

    expect((await findByRole("alert")).textContent).toBe("原密码错误，请核对后重试");
    expect(window.localStorage.getItem(USER_TOKEN_STORAGE_KEY)).toBe("tok-before-password-change");
    expect(queryClient.getQueryData(authKeys.me())).toEqual(user);
    expect(getByRole("dialog", { name: "修改密码" })).toBeTruthy();
    expect(queryByRole("dialog", { name: "登录见屿" })).toBeNull();
  });

  it("clears drafts and validation errors naturally after cancelling and reopening", async () => {
    const harness = renderAuthHarness();
    const { getByLabelText, getByRole, findByText, queryByText, queryByRole } = harness;
    const dialog = await openChangePasswordDialog(harness);

    await fillChangePasswordForm(harness, {
      oldPassword: "OldPassword123", // pragma: allowlist secret
      newPassword: "NewPassword456", // pragma: allowlist secret
      confirmNewPassword: "DifferentPassword", // pragma: allowlist secret
    });
    await fireEvent.click(getByRole("button", { name: "确认修改" }));
    expect(await findByText("两次输入的新密码不一致")).toBeTruthy();

    await fireEvent.click(within(dialog).getByRole("button", { name: "取消" }));
    await waitFor(() => {
      expect(queryByRole("dialog", { name: "修改密码" })).toBeNull();
    });
    await openChangePasswordDialog(harness);

    expect((getByLabelText("原密码") as HTMLInputElement).value).toBe("");
    expect((getByLabelText("新密码") as HTMLInputElement).value).toBe("");
    expect((getByLabelText("确认新密码") as HTMLInputElement).value).toBe("");
    expect(queryByText("两次输入的新密码不一致")).toBeNull();
  });

  it("submits raw passwords, clears business queries, and requires fresh login on success", async () => {
    changePasswordMock.mockResolvedValueOnce(undefined);
    const harness = renderAuthHarness();
    const { getByRole, findByText, queryByRole, queryClient } = harness;
    queryClient.setQueryData(["feed", "list"], [{ postId: "post-1" }]);
    queryClient.setQueryData(["interaction", "collections"], [{ postId: "post-1" }]);
    queryClient.setQueryData(["social", "profile"], [{ userId: "user-1" }]);
    queryClient.setQueryData(["post-editor", "draft"], [{ postId: "post-1" }]);
    const dialog = await openChangePasswordDialog(harness);
    expect(
      within(dialog).getByText("修改成功后将退出当前登录状态，需要使用新密码重新登录。"),
    ).toBeTruthy();

    const oldPassword = "  OldPassword123  "; // pragma: allowlist secret
    const newPassword = "  NewPassword456  "; // pragma: allowlist secret
    await fillChangePasswordForm(harness, {
      oldPassword,
      newPassword,
      confirmNewPassword: newPassword,
    });
    await fireEvent.click(getByRole("button", { name: "确认修改" }));

    await waitFor(() => {
      expect(changePasswordMock).toHaveBeenCalledWith({ oldPassword, newPassword });
    });
    expect(await findByText(RELOGIN_NOTICE)).toBeTruthy();
    expect(window.localStorage.getItem(USER_TOKEN_STORAGE_KEY)).toBeNull();
    expect(queryClient.getQueryData(authKeys.me())).toBeUndefined();
    expect(queryClient.getQueryData(["feed", "list"])).toBeUndefined();
    expect(queryClient.getQueryData(["interaction", "collections"])).toBeUndefined();
    expect(queryClient.getQueryData(["social", "profile"])).toBeUndefined();
    expect(queryClient.getQueryData(["post-editor", "draft"])).toBeUndefined();
    await waitFor(() => {
      expect(queryByRole("dialog", { name: "修改密码" })).toBeNull();
    });
    expect(getByRole("dialog", { name: "登录见屿" })).toBeTruthy();
  });

  it("closes change password on session expiry and does not reopen it after a fresh login", async () => {
    const harness = renderAuthHarness();
    const { authSession, queryClient, queryByRole, findByRole, findByText, user } = harness;
    await openChangePasswordDialog(harness);

    handleUnauthorizedAuthError(
      new ApiError({
        code: AUTH_ERROR_CODES.SESSION_EXPIRED,
        message: "expired",
        httpStatus: 401,
      }),
      authSession,
      queryClient,
    );

    await waitFor(() => {
      expect(queryByRole("dialog", { name: "修改密码" })).toBeNull();
    });
    const loginDialog = await findByRole("dialog", { name: "登录见屿" });
    loginMock.mockResolvedValueOnce({ token: "tok-after-relogin", user } satisfies LoginResp);
    await fireEvent.update(within(loginDialog).getByLabelText("用户名或邮箱"), user.username);
    await fireEvent.update(within(loginDialog).getByLabelText("密码"), "NewPassword456");
    await fireEvent.click(within(loginDialog).getByRole("button", { name: "立即登录" }));

    await waitFor(() => {
      expect(queryByRole("dialog", { name: "登录见屿" })).toBeNull();
    });
    expect(await findByText(user.nickname)).toBeTruthy();
    expect(queryByRole("dialog", { name: "修改密码" })).toBeNull();
    expect(window.localStorage.getItem(USER_TOKEN_STORAGE_KEY)).toBe("tok-after-relogin");
  });

  it("disables the change password entry while logout is pending", async () => {
    let resolveLogout: (() => void) | undefined;
    logoutMock.mockImplementationOnce(
      () =>
        new Promise<void>((resolve) => {
          resolveLogout = () => resolve();
        }),
    );
    const harness = renderAuthHarness();
    const { getByRole, findByRole, queryByRole } = harness;

    await fireEvent.click(getByRole("button", { name: "退出登录" }));
    await waitFor(() => expect(logoutMock).toHaveBeenCalledTimes(1));

    const changePasswordButton = getByRole("button", { name: "修改密码" });
    expect(changePasswordButton.hasAttribute("disabled")).toBe(true);
    await fireEvent.click(changePasswordButton);
    expect(queryByRole("dialog", { name: "修改密码" })).toBeNull();

    resolveLogout?.();
    expect(await findByRole("button", { name: "登录" })).toBeTruthy();
  });
});
