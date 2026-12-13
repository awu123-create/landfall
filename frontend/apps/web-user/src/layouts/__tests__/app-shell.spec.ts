import { cleanup, render } from "@testing-library/vue";
import { afterEach, describe, expect, it, vi } from "vitest";
import { defineComponent } from "vue";
import { createMemoryHistory, createRouter } from "vue-router";
import { AppShell } from "../index";

// 导航壳只负责布局与导航，不测试登录菜单自身的行为，避免把 auth 的依赖拖进来。
vi.mock("@/features/auth", () => ({
  AuthAccountMenu: defineComponent({
    name: "AuthAccountMenu",
    template: "<div data-testid='account-menu' />",
  }),
}));

async function renderShell(path = "/") {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: "/", name: "home", component: { template: "<div />" } },
      { path: "/following", name: "following", component: { template: "<div />" } },
      { path: "/publish", name: "publish", component: { template: "<div />" } },
      { path: "/collections", name: "collections", component: { template: "<div />" } },
      { path: "/me", name: "me", component: { template: "<div />" } },
      { path: "/my-posts", name: "my-posts", component: { template: "<div />" } },
    ],
  });
  await router.push(path);
  await router.isReady();

  return render(AppShell, {
    global: { plugins: [router] },
    slots: { default: "<p data-testid='slot-content'>页面内容</p>" },
  });
}

afterEach(() => {
  cleanup();
});

describe("AppShell", () => {
  it("同时渲染左侧导航与底部标签栏的五个导航项", async () => {
    const { getByRole, getAllByText } = await renderShell();

    const rail = getByRole("complementary", { name: "站点导航" });
    expect(rail).toBeTruthy();

    // 左侧栏与底部栏各渲染一份，因此每个标签出现两次
    for (const label of ["发现", "关注", "收藏", "发布", "我的"]) {
      expect(getAllByText(label)).toHaveLength(2);
    }
  });

  it("为当前路由的导航项标注 aria-current", async () => {
    const { getAllByText } = await renderShell("/");
    const links = getAllByText("发现").map((node) => node.closest("a"));
    const current = links.filter((link) => link?.getAttribute("aria-current") === "page");
    expect(current.length).toBeGreaterThan(0);
  });

  it("已落盘的入口渲染为可跳转链接", async () => {
    const { getAllByText } = await renderShell();

    for (const label of ["发现", "关注", "收藏", "发布", "我的"]) {
      const links = getAllByText(label).map((node) => node.closest("a"));
      expect(links.every((link) => link !== null)).toBe(true);
      expect(links.every((link) => link?.getAttribute("aria-disabled") !== "true")).toBe(true);
    }
  });
  it("渲染插槽传入的页面内容", async () => {
    const { getByTestId } = await renderShell();
    expect(getByTestId("slot-content").textContent).toBe("页面内容");
  });
});
