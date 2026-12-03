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
  it("同时渲染左侧导航与底部标签栏的四个导航项", async () => {
    const { getByRole, getAllByText } = await renderShell();

    const rail = getByRole("complementary", { name: "站点导航" });
    expect(rail).toBeTruthy();

    // 左侧栏与底部栏各渲染一份，因此每个标签出现两次
    for (const label of ["发现", "关注", "发布", "我的作品"]) {
      expect(getAllByText(label)).toHaveLength(2);
    }
  });

  it("为当前路由的导航项标注 aria-current", async () => {
    const { getAllByText } = await renderShell("/");
    const links = getAllByText("发现").map((node) => node.closest("a"));
    const current = links.filter((link) => link?.getAttribute("aria-current") === "page");
    expect(current.length).toBeGreaterThan(0);
  });

  it("未落盘的入口渲染为禁用态而不是死链", async () => {
    const { getAllByText } = await renderShell();

    for (const label of ["关注", "发布"]) {
      const nodes = getAllByText(label).map((node) => node.parentElement);
      const disabled = nodes.filter((node) => node?.getAttribute("aria-disabled") === "true");
      expect(disabled.length).toBeGreaterThan(0);
      expect(nodes.some((node) => node?.tagName === "A")).toBe(false);
    }
  });

  it("渲染插槽传入的页面内容", async () => {
    const { getByTestId } = await renderShell();
    expect(getByTestId("slot-content").textContent).toBe("页面内容");
  });
});
