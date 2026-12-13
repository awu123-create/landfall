import {
  ApiError,
  type AdminRoleResp,
  type AdminUserResp,
  type AuthUserResp,
  type PageResultAdminUserResp,
} from "@landfall/shared";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { cleanup, fireEvent, render, waitFor, within } from "@testing-library/vue";
import { createPinia, setActivePinia } from "pinia";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { createMemoryHistory, createRouter } from "vue-router";
import { useAdminSessionStore } from "@/stores/admin-session";
import UsersPanel from "../UsersPanel.vue";

const listUsersMock = vi.fn<() => Promise<PageResultAdminUserResp>>();
const listRolesMock = vi.fn<() => Promise<AdminRoleResp[]>>();
const replaceUserRolesMock = vi.fn<() => Promise<void>>();

vi.mock("@landfall/shared", async (importOriginal) => {
  const actual = await importOriginal<typeof import("@landfall/shared")>();
  return {
    ...actual,
    listUsers: (...args: unknown[]) => listUsersMock(...(args as [])),
    listRoles: (...args: unknown[]) => listRolesMock(...(args as [])),
    replaceUserRoles: (...args: unknown[]) => replaceUserRolesMock(...(args as [])),
  };
});

const ROLE: AdminRoleResp = {
  roleId: "019ac0d6-d400-7000-8000-000000000401",
  code: "ROLE_MODERATOR",
  name: "内容审核员",
  description: "负责评论复审",
  builtin: false,
  permissionIds: [],
  permissionCodes: [],
  createdAt: "2026-12-08T06:00:00Z",
  updatedAt: "2026-12-08T06:00:00Z",
};

function createUser(): AdminUserResp {
  return {
    userId: "019ac0d6-d400-7000-8000-000000000402",
    username: "island-walker",
    nickname: "环岛步行家",
    email: "walker@example.com",
    status: "NORMAL",
    roles: [{ roleId: ROLE.roleId, code: ROLE.code, name: ROLE.name }],
    createdAt: "2026-12-08T06:00:00Z",
    updatedAt: "2026-12-08T06:00:00Z",
  };
}

function createSessionUser(permissions: string[]): AuthUserResp {
  return {
    userId: "019ac0d6-d400-7000-8000-000000000403",
    username: "admin",
    nickname: "后台管理员",
    email: "admin@example.com",
    bio: "",
    roles: ["ROLE_ADMIN"],
    permissions,
    status: "NORMAL",
  };
}

async function renderPanel(permissions: string[]) {
  const pinia = createPinia();
  setActivePinia(pinia);
  const session = useAdminSessionStore(pinia);
  session.applySession("admin-token", createSessionUser(permissions));
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [{ path: "/users", name: "admin-users", component: UsersPanel }],
  });
  await router.push("/users");
  await router.isReady();
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(UsersPanel, {
    global: { plugins: [pinia, [VueQueryPlugin, { queryClient }], router] },
  });
}

describe("UsersPanel", () => {
  afterEach(cleanup);

  beforeEach(() => {
    listUsersMock.mockReset();
    listRolesMock.mockReset();
    replaceUserRolesMock.mockReset();
    listUsersMock.mockResolvedValue({
      items: [createUser()],
      page: 1,
      pageSize: 10,
      total: 1,
      hasMore: false,
    });
  });

  it("缺少角色管理权限时挂载不预拉角色列表，并禁用角色按钮", async () => {
    const { findByRole } = await renderPanel(["admin:access", "admin:user:manage"]);

    const button = await findByRole("button", { name: "分配用户 island-walker 的角色" });
    expect(button).toHaveProperty("disabled", true);
    expect(button.getAttribute("title")).toBe("需要角色管理权限");
    expect(listRolesMock).not.toHaveBeenCalled();
  });

  it("保存角色失败时错误展示在弹窗内且弹窗不关闭", async () => {
    listRolesMock.mockResolvedValueOnce([ROLE]);
    replaceUserRolesMock.mockRejectedValueOnce(
      new ApiError({
        code: 40900,
        message: "角色绑定已变化",
        httpStatus: 409,
        traceId: "trace-user-roles",
      }),
    );
    const { findByRole, getByRole } = await renderPanel([
      "admin:access",
      "admin:user:manage",
      "admin:role:manage",
    ]);

    const rolesButton = await findByRole("button", { name: "分配用户 island-walker 的角色" });
    expect(rolesButton).toHaveProperty("disabled", false);
    await fireEvent.click(rolesButton);
    const dialog = await findByRole("dialog");
    await within(dialog).findByRole("checkbox", { name: "授予角色 内容审核员" });
    const saveButton = within(dialog).getByRole("button", { name: "保存角色" });
    await waitFor(() => {
      expect(saveButton).toHaveProperty("disabled", false);
    });
    await fireEvent.click(saveButton);

    const alert = await within(dialog).findByRole("alert");
    expect(alert.textContent).toContain("trace-user-roles");
    expect(getByRole("dialog")).toBe(dialog);
    expect(listRolesMock).toHaveBeenCalledOnce();
  });
});
