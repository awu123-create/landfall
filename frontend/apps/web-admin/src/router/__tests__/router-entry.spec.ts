import type { AuthUserResp } from "@landfall/shared";
import { createPinia, setActivePinia } from "pinia";
import { beforeEach, describe, expect, it } from "vitest";
import { useAdminSessionStore } from "@/stores/admin-session";
import { router } from "../index";

function createUser(permissions: string[]): AuthUserResp {
  return {
    userId: "019ac0d6-d400-7000-8000-000000000501",
    username: "moderator",
    nickname: "后台审核员",
    email: "moderator@example.com",
    bio: "",
    roles: ["ROLE_MODERATOR"],
    permissions,
    status: "NORMAL",
  };
}

function applySession(permissions: string[]): void {
  const pinia = createPinia();
  setActivePinia(pinia);
  useAdminSessionStore(pinia).applySession("admin-token", createUser(permissions));
}

describe("后台动态落地路由", () => {
  beforeEach(() => {
    setActivePinia(createPinia());
  });

  it("评论审核员访问根路径、未知路径与登录页都落到评论管理", async () => {
    applySession(["admin:access", "admin:comment:manage"]);

    await router.push("/");
    expect(router.currentRoute.value.name).toBe("admin-comments");

    await router.push("/legacy-admin-entry");
    expect(router.currentRoute.value.name).toBe("admin-comments");

    await router.push({ name: "admin-login", query: { redirect: "/dashboard" } });
    expect(router.currentRoute.value.name).toBe("admin-comments");
  });

  it("敏感词管理员访问根路径落到敏感词库", async () => {
    applySession(["admin:access", "admin:word:manage"]);

    await router.push("/");
    expect(router.currentRoute.value.name).toBe("admin-words");
  });

  it("内容复审员访问根路径落到内容复审队列", async () => {
    applySession(["admin:access", "admin:audit:review"]);

    await router.push("/");
    expect(router.currentRoute.value.name).toBe("admin-audit-queue");
  });

  it("仅持后台准入时访问根路径落到 403", async () => {
    applySession(["admin:access"]);

    await router.push("/");
    expect(router.currentRoute.value.name).toBe("admin-forbidden");
  });

  it("评论审核员显式访问无权限书签仍落到 403", async () => {
    applySession(["admin:access", "admin:comment:manage"]);

    await router.push("/dashboard");
    expect(router.currentRoute.value.name).toBe("admin-forbidden");
    expect(router.currentRoute.value.query.perm).toBe("admin:stat:view");
  });

  it("未登录访问根路径落到登录页", async () => {
    const pinia = createPinia();
    setActivePinia(pinia);
    useAdminSessionStore(pinia).clearSession();

    await router.push("/");
    expect(router.currentRoute.value.name).toBe("admin-login");
  });
});
