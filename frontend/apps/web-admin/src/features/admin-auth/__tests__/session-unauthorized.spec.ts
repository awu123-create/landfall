import {
  AUTH_ERROR_CODES,
  ApiError,
  type AuthUserResp,
  type LoginReq,
  type LoginResp,
} from "@landfall/shared";
import { getLoginMockHandler, useMockHandlers } from "@landfall/shared/mocks";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { cleanup, fireEvent, render, waitFor } from "@testing-library/vue";
import { createPinia } from "pinia";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { createMemoryHistory, createRouter } from "vue-router";
import { useAdminSessionStore } from "@/stores/admin-session";
import LoginForm from "../LoginForm.vue";
import { adminAuthKeys } from "../queries";
import { handleAdminForbiddenError, handleAdminUnauthorized } from "../session-unauthorized";

const loginMock = vi.fn<(req: LoginReq) => Promise<LoginResp>>();

function createUser(overrides: Partial<AuthUserResp> = {}): AuthUserResp {
  return {
    userId: "019ac0d6-d400-7000-8000-000000000301",
    username: "moderator",
    nickname: "评论审核员",
    email: "moderator@example.com",
    bio: "",
    roles: ["ROLE_MODERATOR"],
    permissions: ["admin:access", "admin:comment:manage"],
    status: "NORMAL",
    ...overrides,
  };
}

function createTestRouter() {
  return createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: "/login", name: "admin-login", component: { template: "<div />" } },
      { path: "/403", name: "admin-forbidden", component: { template: "<div />" } },
      { path: "/users", name: "admin-users", component: { template: "<div />" } },
    ],
  });
}

describe("handleAdminUnauthorized", () => {
  afterEach(cleanup);

  it("清空会话与全部查询缓存，并保留当前功能页回跳地址", async () => {
    const router = createTestRouter();
    await router.push("/users?page=2");
    const queryClient = new QueryClient();
    queryClient.setQueryData(["admin", "users"], ["旧账号数据"]);
    const clearSession = vi.fn();

    handleAdminUnauthorized({ clearSession, queryClient, router });
    handleAdminUnauthorized({ clearSession, queryClient, router });

    await waitFor(() => {
      expect(router.currentRoute.value.name).toBe("admin-login");
    });
    expect(router.currentRoute.value.query.redirect).toBe("/users?page=2");
    expect(clearSession).toHaveBeenCalledTimes(2);
    expect(queryClient.getQueryCache().getAll()).toHaveLength(0);
  });

  it("在 403 页触发会话失效时不把 403 写入回跳地址", async () => {
    const router = createTestRouter();
    await router.push("/403?perm=admin:post:manage");
    const queryClient = new QueryClient();
    const clearSession = vi.fn();

    handleAdminUnauthorized({ clearSession, queryClient, router });

    await waitFor(() => {
      expect(router.currentRoute.value.name).toBe("admin-login");
    });
    expect(router.currentRoute.value.query.redirect).toBeUndefined();
    expect(clearSession).toHaveBeenCalledOnce();
  });

  it("已经位于登录页时不重复导航或生成登录页自回跳", async () => {
    const router = createTestRouter();
    await router.push("/login");
    const replaceSpy = vi.spyOn(router, "replace");
    const queryClient = new QueryClient();

    handleAdminUnauthorized({ clearSession: vi.fn(), queryClient, router });

    expect(replaceSpy).not.toHaveBeenCalled();
    expect(router.currentRoute.value.query.redirect).toBeUndefined();
  });

  it("已登录管理员被踢下线（20004）时清理会话回登录页，普通 403 与游客登录失败不清会话", async () => {
    const router = createTestRouter();
    await router.push("/users");
    const queryClient = new QueryClient();
    queryClient.setQueryData(["admin", "users"], ["敏感列表"]);
    const clearSession = vi.fn();
    const deps = { clearSession, queryClient, router };
    const bannedError = new ApiError({
      code: AUTH_ERROR_CODES.ACCOUNT_BANNED,
      message: "账号已被封禁",
      httpStatus: 403,
    });

    handleAdminForbiddenError(bannedError, "admin-token", deps);
    await waitFor(() => expect(router.currentRoute.value.name).toBe("admin-login"));
    expect(clearSession).toHaveBeenCalledTimes(1);
    expect(queryClient.getQueryData(["admin", "users"])).toBeUndefined();

    clearSession.mockClear();
    handleAdminForbiddenError(
      new ApiError({ code: AUTH_ERROR_CODES.FORBIDDEN, message: "无权限", httpStatus: 403 }),
      "admin-token",
      deps,
    );
    handleAdminForbiddenError(bannedError, null, deps);
    expect(clearSession).not.toHaveBeenCalled();
  });
});

describe("管理员切号缓存隔离", () => {
  afterEach(cleanup);

  beforeEach(() => {
    loginMock.mockReset();
    useMockHandlers(getLoginMockHandler(async ({ request }) => loginMock(await request.json())));
  });

  it("登录成功先清除前任账号缓存，再写入新会话", async () => {
    const user = createUser();
    loginMock.mockResolvedValueOnce({ token: "new-token", user });
    const pinia = createPinia();
    const session = useAdminSessionStore(pinia);
    session.applySession("old-token", createUser({ username: "previous-admin" }));
    const queryClient = new QueryClient();
    queryClient.setQueryData(["admin", "posts"], ["前任账号作品缓存"]);

    const { getByLabelText, getByRole } = render(LoginForm, {
      global: { plugins: [pinia, [VueQueryPlugin, { queryClient }]] },
    });
    await fireEvent.update(getByLabelText("管理员账号"), "moderator");
    await fireEvent.update(getByLabelText("密码"), "correct-password");
    await fireEvent.click(getByRole("button", { name: "登录" }));

    await waitFor(() => {
      expect(session.token).toBe("new-token");
    });
    expect(queryClient.getQueryData(["admin", "posts"])).toBeUndefined();
    expect(queryClient.getQueryData(adminAuthKeys.me())).toEqual(user);
    expect(queryClient.getQueryCache().getAll()).toHaveLength(1);
  });
});
