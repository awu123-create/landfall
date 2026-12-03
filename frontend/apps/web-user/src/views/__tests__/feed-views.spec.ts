import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { cleanup, fireEvent, render, waitFor } from "@testing-library/vue";
import { createPinia } from "pinia";
import { afterEach, beforeAll, describe, expect, it, vi } from "vitest";
import { defineComponent } from "vue";
import { createMemoryHistory, createRouter } from "vue-router";
import DiscoverView from "../DiscoverView.vue";
import MyPostsView from "../MyPostsView.vue";
import PostDetailView from "../PostDetailView.vue";
import SearchView from "../SearchView.vue";

// 导航壳里的登录菜单会打真实请求，页面测试只关心内容区，这里替换掉。
vi.mock("@/features/auth", () => ({
  AuthAccountMenu: defineComponent({ name: "AuthAccountMenu", template: "<div />" }),
}));

beforeAll(() => {
  if (typeof globalThis.IntersectionObserver === "undefined") {
    globalThis.IntersectionObserver = class {
      observe(): void {}
      unobserve(): void {}
      disconnect(): void {}
      takeRecords(): [] {
        return [];
      }
    } as unknown as typeof IntersectionObserver;
  }
});

afterEach(() => {
  cleanup();
});

async function renderPage(path: string, component: unknown) {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: "/", name: "discover", component: DiscoverView },
      { path: "/posts/:postId", name: "post-detail", component: PostDetailView },
      { path: "/my-posts", name: "my-posts", component: MyPostsView },
      { path: "/search", name: "search", component: SearchView },
    ],
  });
  await router.push(path);
  await router.isReady();

  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const utils = render(component as never, {
    global: { plugins: [createPinia(), router, [VueQueryPlugin, { queryClient }] as never] },
  });
  return { ...utils, router };
}

describe("DiscoverView", () => {
  it("加载完成后渲染瀑布流卡片", async () => {
    const { findAllByTestId } = await renderPage("/", DiscoverView);

    await waitFor(async () => {
      expect(await findAllByTestId("post-card")).toHaveLength(10);
    });
  });

  it("点击卡片跳转到作品详情路由", async () => {
    const { findAllByRole, router } = await renderPage("/", DiscoverView);
    const cards = await findAllByRole("button");
    const firstCard = cards.at(0);
    if (!firstCard) throw new Error("发现页没有渲染出卡片");

    await fireEvent.click(firstCard);

    await waitFor(() => {
      expect(router.currentRoute.value.name).toBe("post-detail");
      expect(router.currentRoute.value.params.postId).toBe("mock-post-1");
    });
  });
});

describe("PostDetailView", () => {
  it("渲染标题、正文、评分与互动挂载点", async () => {
    const { findByText, getByTestId } = await renderPage("/posts/mock-post-1", PostDetailView);

    expect(await findByText("在厦门住到了会呼吸的海景民宿")).toBeTruthy();
    expect(getByTestId("post-media")).toBeTruthy();
    expect(getByTestId("interaction-mount")).toBeTruthy();
  });

  it("作品不存在时展示「不存在或无权查看」", async () => {
    const { findByTestId } = await renderPage("/posts/unknown-id", PostDetailView);

    expect(await findByTestId("post-not-found")).toBeTruthy();
  });
});

describe("MyPostsView", () => {
  it("按列表展示我的作品，并标出下架状态", async () => {
    const { findByTestId, findAllByText } = await renderPage("/my-posts", MyPostsView);

    expect(await findByTestId("my-posts-list")).toBeTruthy();
    expect((await findAllByText("已下架")).length).toBeGreaterThan(0);
    expect((await findAllByText("仅自己可见")).length).toBeGreaterThan(0);
  });

  it("标题栏显示作品总数", async () => {
    const { findByText } = await renderPage("/my-posts", MyPostsView);

    expect(await findByText(/共 6 篇/)).toBeTruthy();
  });
});

describe("SearchView", () => {
  it("没有筛选条件时提示先选择条件，而不是空列表", async () => {
    const { findByTestId } = await renderPage("/search", SearchView);

    expect(await findByTestId("search-hint")).toBeTruthy();
  });

  it("带关键词时渲染匹配的作品卡片", async () => {
    const { findAllByRole, findByTestId } = await renderPage("/search?keyword=海景", SearchView);

    expect(await findByTestId("feed-grid")).toBeTruthy();
    expect((await findAllByRole("button")).length).toBeGreaterThan(0);
  });
});
