import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { cleanup, fireEvent, render, waitFor } from "@testing-library/vue";
import { createPinia } from "pinia";
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { defineComponent } from "vue";
import { createMemoryHistory, createRouter } from "vue-router";
import DiscoverView from "../DiscoverView.vue";
import MyPostsView from "../MyPostsView.vue";
import PostDetailView from "../PostDetailView.vue";
import SearchView from "../SearchView.vue";

// 导航壳里的登录菜单会打真实请求，页面测试只关心内容区，这里替换掉。
vi.mock("@/features/auth", () => ({
  useCurrentUserQuery: () => ({ data: { value: null } }),
  AuthAccountMenu: defineComponent({ name: "AuthAccountMenu", template: "<div />" }),
}));

vi.mock("@/features/social", () => ({
  FollowButton: defineComponent({
    name: "FollowButton",
    template: "<button type=button>关注</button>",
  }),
}));

// 页面已切到真实接口，测试用桩替换生成的请求函数，避免 happy-dom 发包。
const {
  listFeedMock,
  getDetailMock,
  searchMock,
  listMineMock,
  interactionStateMock,
  ratingStateMock,
  listCommentsMock,
} = vi.hoisted(() => ({
  listFeedMock: vi.fn(),
  getDetailMock: vi.fn(),
  searchMock: vi.fn(),
  listMineMock: vi.fn(),
  // 详情页内嵌包 4 的互动区（点赞收藏 / 评分 / 评论）会读接口，这里一并打桩避免真实发包。
  interactionStateMock: vi.fn(),
  ratingStateMock: vi.fn(),
  listCommentsMock: vi.fn(),
}));

vi.mock("@landfall/shared", async (importOriginal) => {
  const actual = await importOriginal<typeof import("@landfall/shared")>();
  return {
    ...actual,
    listFeed: listFeedMock,
    getDetail: getDetailMock,
    search: searchMock,
    listMine: listMineMock,
    interactionState: interactionStateMock,
    ratingState: ratingStateMock,
    listComments: listCommentsMock,
  };
});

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

function apiSummary(index: number) {
  return {
    postId: `p-${index}`,
    title: `作品 ${index}`,
    coverUrl: undefined,
    contentType: "TEXT",
    createdAt: "2026-12-01T02:00:00Z",
    author: { userId: `u-${index}`, nickname: "阿屿", avatarUrl: null },
    tags: [],
    stats: { likeCount: 1, collectCount: 0, commentCount: 0, ratingCount: 0, ratingAvg: 0 },
  };
}

function apiPage(count: number) {
  return {
    items: Array.from({ length: count }, (_, index) => apiSummary(index)),
    page: 1,
    pageSize: 24,
    total: count,
    hasMore: false,
  };
}

beforeEach(() => {
  // 页面测试走真接口分支（用桩替换请求函数），关掉演示数据开关。
  vi.stubEnv("VITE_USE_MOCK_FEED", "false");
  interactionStateMock.mockResolvedValue({
    liked: false,
    likeCount: 0,
    collected: false,
    collectCount: 0,
  });
  ratingStateMock.mockResolvedValue({ avg: 0, count: 0, myScore: null });
  listCommentsMock.mockResolvedValue({
    items: [],
    page: 1,
    pageSize: 20,
    total: 0,
    hasMore: false,
  });
  listFeedMock.mockResolvedValue(apiPage(10));
  searchMock.mockResolvedValue(apiPage(1));
  getDetailMock.mockResolvedValue({
    ...apiSummary(0),
    title: "在厦门住到了会呼吸的海景民宿",
    content: "正文",
    media: [],
    rating: { avg: 4.2, count: 12 },
    currentUser: undefined,
  });
  listMineMock.mockResolvedValue({
    ...apiPage(6),
    items: [
      { ...apiSummary(0), visibility: "PUBLIC", status: "PUBLISHED" },
      { ...apiSummary(1), visibility: "PRIVATE", status: "PUBLISHED" },
      { ...apiSummary(2), visibility: "FRIENDS", status: "TAKEDOWN" },
      { ...apiSummary(3), visibility: "PUBLIC", status: "PUBLISHED" },
      { ...apiSummary(4), visibility: "PUBLIC", status: "PUBLISHED" },
      { ...apiSummary(5), visibility: "PUBLIC", status: "PUBLISHED" },
    ],
  });
});

afterEach(() => {
  cleanup();
  vi.clearAllMocks();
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
    const { findAllByTestId, router } = await renderPage("/", DiscoverView);
    const cards = await findAllByTestId("post-card");
    const firstCard = cards.at(0);
    if (!firstCard) throw new Error("发现页没有渲染出卡片");

    await fireEvent.click(firstCard.querySelector("button") as HTMLElement);

    await waitFor(() => {
      expect(router.currentRoute.value.name).toBe("post-detail");
    });
  });
});

describe("PostDetailView", () => {
  it("渲染标题、媒体区与互动挂载点", async () => {
    const { findByText, getByTestId } = await renderPage("/posts/p-0", PostDetailView);

    expect(await findByText("在厦门住到了会呼吸的海景民宿")).toBeTruthy();
    expect(getByTestId("interaction-mount")).toBeTruthy();
  });

  it("接口返回 30001 时展示「不存在或无权查看」", async () => {
    const { ApiError } = await import("@landfall/shared");
    getDetailMock.mockRejectedValueOnce(
      new ApiError({ code: 30001, message: "not found", httpStatus: 404 }),
    );

    const { findByTestId } = await renderPage("/posts/unknown", PostDetailView);

    expect(await findByTestId("post-not-found")).toBeTruthy();
  });
});

describe("MyPostsView", () => {
  it("按列表展示我的作品，并标出下架与可见范围", async () => {
    const { findByTestId, findAllByText } = await renderPage("/my-posts", MyPostsView);

    expect(await findByTestId("my-posts-list")).toBeTruthy();
    expect((await findAllByText("已下架")).length).toBeGreaterThan(0);
    expect((await findAllByText("仅自己可见")).length).toBeGreaterThan(0);
  });
});

describe("SearchView", () => {
  it("没有筛选条件时提示先选择条件，而不是空列表", async () => {
    const { findByTestId } = await renderPage("/search", SearchView);

    expect(await findByTestId("search-hint")).toBeTruthy();
  });

  it("带关键词时渲染匹配的作品卡片", async () => {
    const { findAllByTestId } = await renderPage("/search?keyword=海景", SearchView);

    await waitFor(async () => {
      expect((await findAllByTestId("post-card")).length).toBeGreaterThan(0);
    });
  });
});
