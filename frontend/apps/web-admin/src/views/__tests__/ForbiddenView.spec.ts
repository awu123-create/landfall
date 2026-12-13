import type { AuthUserResp } from "@landfall/shared";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { cleanup, fireEvent, render, waitFor } from "@testing-library/vue";
import { createPinia } from "pinia";
import { afterEach, describe, expect, it } from "vitest";
import { createMemoryHistory, createRouter } from "vue-router";
import { useAdminSessionStore } from "@/stores/admin-session";
import ForbiddenView from "../ForbiddenView.vue";

function createUser(permissions: string[]): AuthUserResp {
  return {
    userId: "019ac0d6-d400-7000-8000-000000000302",
    username: "moderator",
    nickname: "评论审核员",
    email: "moderator@example.com",
    bio: "",
    roles: ["ROLE_MODERATOR"],
    permissions,
    status: "NORMAL",
  };
}

describe("ForbiddenView", () => {
  afterEach(cleanup);

  it("为持有部分模块权限的管理员提供可访问页面入口", async () => {
    const pinia = createPinia();
    const session = useAdminSessionStore(pinia);
    session.applySession("moderator-token", createUser(["admin:access", "admin:comment:manage"]));
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: "/403", name: "admin-forbidden", component: ForbiddenView },
        { path: "/comments", name: "admin-comments", component: { template: "<div />" } },
      ],
    });
    await router.push("/403?perm=admin:post:manage");
    await router.isReady();
    const queryClient = new QueryClient();

    const { findByRole } = render(ForbiddenView, {
      global: { plugins: [pinia, [VueQueryPlugin, { queryClient }], router] },
    });

    await fireEvent.click(await findByRole("button", { name: "前往可访问页面" }));
    await waitFor(() => {
      expect(router.currentRoute.value.name).toBe("admin-comments");
    });
  });
});
