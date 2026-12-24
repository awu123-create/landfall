import type { PageResultPostSummaryResp, PostSummaryResp } from "@landfall/shared";
import {
  getGetDetailMockHandler,
  getGetEditDraftMockHandler,
  getInteractionStateMockHandler,
  getListCommentsMockHandler,
  getListFeedMockHandler,
  getListFollowingFeedMockHandler,
  getListMineMockHandler,
  getRatingStateMockHandler,
  getSearchMockHandler,
  mockError,
  useMockHandlers,
} from "@landfall/shared/mocks";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { cleanup, fireEvent, render, waitFor } from "@testing-library/vue";
import { http } from "msw";
import { createPinia } from "pinia";
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { defineComponent } from "vue";
import { createMemoryHistory, createRouter } from "vue-router";
import { USER_TOKEN_STORAGE_KEY, useAuthSessionStore } from "@/stores/auth-session";
import DiscoverView from "../DiscoverView.vue";
import FollowingView from "../FollowingView.vue";
import MyPostsView from "../MyPostsView.vue";
import PostDetailView from "../PostDetailView.vue";
import PostEditorView from "../PostEditorView.vue";
import SearchView from "../SearchView.vue";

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

const {
  listFeedMock,
  listFollowingFeedMock,
  getDetailMock,
  getEditDraftMock,
  searchMock,
  listMineMock,
  interactionStateMock,
  ratingStateMock,
  listCommentsMock,
} = vi.hoisted(() => ({
  listFeedMock: vi.fn(),
  listFollowingFeedMock: vi.fn(),
  getDetailMock: vi.fn(),
  getEditDraftMock: vi.fn(),
  searchMock: vi.fn(),
  listMineMock: vi.fn(),
  interactionStateMock: vi.fn(),
  ratingStateMock: vi.fn(),
  listCommentsMock: vi.fn(),
}));

beforeAll(() => {
  globalThis.IntersectionObserver = class {
    observe(): void {}
    unobserve(): void {}
    disconnect(): void {}
    takeRecords(): [] {
      return [];
    }
  } as unknown as typeof IntersectionObserver;
});

function apiSummary(index: number): PostSummaryResp {
  return {
    postId: `p-${index}`,
    title: `作品 ${index}`,
    coverUrl: undefined,
    contentType: "TEXT",
    createdAt: "2026-12-01T02:00:00Z",
    author: { userId: `u-${index}`, nickname: "阿屿", avatarUrl: undefined },
    tags: [],
    stats: { likeCount: 1, collectCount: 0, commentCount: 0, ratingCount: 0, ratingAvg: 0 },
  };
}

function apiPage(count: number, hasMore = false, page = 1): PageResultPostSummaryResp {
  return {
    items: Array.from({ length: count }, (_, index) => apiSummary(index)),
    page,
    pageSize: 24,
    total: count,
    hasMore,
  };
}

function readQuery(request: Request) {
  const searchParams = new URL(request.url).searchParams;
  return Object.fromEntries(
    [...new Set(searchParams.keys())].map((key) => {
      if (key === "tagIds") return [key, searchParams.getAll(key)] as const;
      const value = searchParams.get(key) ?? "";
      return [key, ["page", "pageSize"].includes(key) ? Number(value) : value] as const;
    }),
  );
}

beforeEach(() => {
  window.localStorage.clear();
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
  listFollowingFeedMock.mockResolvedValue(apiPage(0));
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
  useMockHandlers(
    getListFeedMockHandler(({ request }) => listFeedMock(readQuery(request))),
    getListFollowingFeedMockHandler(({ request }) => listFollowingFeedMock(readQuery(request))),
    getSearchMockHandler(({ request }) => searchMock(readQuery(request))),
    getGetDetailMockHandler(({ params }) => getDetailMock(params.postId)),
    getGetEditDraftMockHandler(({ params }) => getEditDraftMock(params.postId)),
    getListMineMockHandler(({ request }) => listMineMock(readQuery(request))),
    getInteractionStateMockHandler(({ params }) => interactionStateMock(params.postId)),
    getRatingStateMockHandler(({ params }) => ratingStateMock(params.postId)),
    getListCommentsMockHandler(({ params, request }) =>
      listCommentsMock(params.postId, readQuery(request)),
    ),
  );
});

afterEach(() => {
  cleanup();
  vi.clearAllMocks();
  vi.unstubAllEnvs();
  window.localStorage.clear();
});

async function renderPage(
  path: string,
  component: unknown,
  options: { authenticated?: boolean; from?: string } = {},
) {
  if (options.authenticated) {
    window.localStorage.setItem(USER_TOKEN_STORAGE_KEY, "tok-page-test");
  }
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: "/", name: "discover", component: DiscoverView },
      { path: "/following", name: "following", component: FollowingView },
      { path: "/posts/:postId", name: "post-detail", component: PostDetailView },
      { path: "/posts/:postId/edit", name: "post-edit", component: PostEditorView },
      { path: "/my-posts", name: "my-posts", component: MyPostsView },
      { path: "/search", name: "search", component: SearchView },
      { path: "/collections", name: "collections", component: { template: "<div />" } },
      { path: "/publish", name: "publish", component: { template: "<div />" } },
      { path: "/me", name: "me", component: { template: "<div />" } },
      { path: "/u/:userId", name: "profile", component: { template: "<div />" } },
    ],
  });
  if (options.from) await router.push(options.from);
  await router.push(path);
  await router.isReady();

  const pinia = createPinia();
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const utils = render(component as never, {
    global: { plugins: [pinia, router, [VueQueryPlugin, { queryClient }] as never] },
  });
  return { ...utils, router, pinia, queryClient };
}

describe("DiscoverView", () => {
  it("加载完成后渲染瀑布流卡片", async () => {
    const { findAllByTestId } = await renderPage("/", DiscoverView);

    await waitFor(async () => expect(await findAllByTestId("post-card")).toHaveLength(10));
  });

  it("点击卡片跳转到作品详情路由", async () => {
    const { findByRole, router } = await renderPage("/", DiscoverView);

    await fireEvent.click(await findByRole("button", { name: "查看作品：作品 0" }));

    await waitFor(() => expect(router.currentRoute.value.name).toBe("post-detail"));
  });

  it("排序栏旁的搜索框回车跳转搜索页并携带关键词", async () => {
    const { getByLabelText, router } = await renderPage("/", DiscoverView);
    const input = getByLabelText("快捷搜索关键词") as HTMLInputElement;
    await fireEvent.update(input, "海风");
    const form = input.closest("form");
    if (!form) throw new Error("quick search form missing");
    await fireEvent.submit(form);

    await waitFor(() => expect(router.currentRoute.value.name).toBe("search"));
    expect(router.currentRoute.value.query.keyword).toBe("海风");
  });
});

describe("PostDetailView", () => {
  it("渲染标题、媒体区与互动挂载点", async () => {
    const { findByText, getByTestId } = await renderPage("/posts/p-0", PostDetailView);

    expect(await findByText("在厦门住到了会呼吸的海景民宿")).toBeTruthy();
    expect(getByTestId("interaction-mount")).toBeTruthy();
  });

  it("只保留一排可点击互动按钮，点评论聚焦评论输入框", async () => {
    const { findByRole, getAllByRole, getByLabelText } = await renderPage(
      "/posts/p-0",
      PostDetailView,
    );
    await findByRole("button", { name: "点赞" });

    expect(getAllByRole("button", { name: "点赞" })).toHaveLength(1);
    const commentButton = await findByRole("button", { name: "评论" });
    await fireEvent.click(commentButton);

    await waitFor(() => {
      expect(document.activeElement).toBe(getByLabelText("评论内容"));
    });
  });

  it("接口返回 30001 时展示「不存在或无权查看」", async () => {
    useMockHandlers(
      http.get("*/api/v1/public/posts/unknown", () => mockError(404, 30001, "not found")),
    );

    const { findByTestId } = await renderPage("/posts/unknown", PostDetailView);

    expect(await findByTestId("post-not-found")).toBeTruthy();
  });

  it("有站内历史时返回来源路由", async () => {
    const { findByRole, router } = await renderPage("/posts/p-0", PostDetailView, { from: "/" });

    await fireEvent.click(await findByRole("button", { name: "返回" }));

    await waitFor(() => expect(router.currentRoute.value.name).toBe("discover"));
  });

  it("外链直开没有站内历史时回退发现页", async () => {
    const { findByRole, router } = await renderPage("/posts/p-0", PostDetailView);

    await fireEvent.click(await findByRole("button", { name: "返回" }));

    await waitFor(() => expect(router.currentRoute.value.name).toBe("discover"));
  });
});

describe("restricted feed views", () => {
  it("登录后按列表展示我的作品，并标出下架与可见范围", async () => {
    const { findByTestId, findAllByText } = await renderPage("/my-posts", MyPostsView, {
      authenticated: true,
    });

    expect(await findByTestId("my-posts-list")).toBeTruthy();
    expect((await findAllByText("已下架")).length).toBeGreaterThan(0);
    expect((await findAllByText("仅自己可见")).length).toBeGreaterThan(0);
  });

  it("游客访问关注页不发请求、不弹登录框", async () => {
    const { findByRole, pinia } = await renderPage("/following", FollowingView);

    expect(await findByRole("button", { name: "登录 / 注册" })).toBeTruthy();
    expect(listFollowingFeedMock).not.toHaveBeenCalled();
    expect(useAuthSessionStore(pinia).isAuthDialogOpen).toBe(false);
  });

  it("游客访问我的作品不发请求、不弹登录框", async () => {
    const { findByRole, pinia } = await renderPage("/my-posts", MyPostsView);

    expect(await findByRole("button", { name: "登录 / 注册" })).toBeTruthy();
    expect(listMineMock).not.toHaveBeenCalled();
    expect(useAuthSessionStore(pinia).isAuthDialogOpen).toBe(false);
  });

  it("游客访问编辑页不读取草稿、不弹登录框", async () => {
    const { findByRole, pinia } = await renderPage("/posts/p-0/edit", PostEditorView);

    expect(await findByRole("button", { name: "登录 / 注册" })).toBeTruthy();
    expect(getEditDraftMock).not.toHaveBeenCalled();
    expect(useAuthSessionStore(pinia).isAuthDialogOpen).toBe(false);
  });
});

describe("SearchView", () => {
  it("没有筛选条件时提示先选择条件，而不是空列表", async () => {
    const { findByTestId } = await renderPage("/search", SearchView);

    expect(await findByTestId("search-hint")).toBeTruthy();
    expect(searchMock).not.toHaveBeenCalled();
  });

  it("空条件页输入关键词提交后响应式发起检索", async () => {
    const { getByLabelText, getByRole, findAllByTestId } = await renderPage("/search", SearchView);

    await fireEvent.update(getByLabelText("搜索关键词"), "  海景  ");
    await fireEvent.click(getByRole("button", { name: "搜索" }));

    await waitFor(() =>
      expect(searchMock).toHaveBeenCalledWith(
        expect.objectContaining({ keyword: "海景", page: 1 }),
      ),
    );
    expect(await findAllByTestId("post-card")).toHaveLength(1);
  });

  it("带关键词时渲染匹配的作品卡片", async () => {
    const { findAllByTestId } = await renderPage("/search?keyword=海景", SearchView);

    await waitFor(async () =>
      expect((await findAllByTestId("post-card")).length).toBeGreaterThan(0),
    );
  });

  it("日期倒挂展示拦截提示且不发请求", async () => {
    const { findByRole, getByLabelText } = await renderPage(
      "/search?from=2026-12-03&to=2026-12-01",
      SearchView,
    );

    expect((await findByRole("alert")).textContent).toContain("起始日期不能晚于结束日期");
    expect(getByLabelText("发布日起点").getAttribute("max")).toBe("2026-12-01");
    expect(getByLabelText("发布日终点").getAttribute("min")).toBe("2026-12-03");
    expect(searchMock).not.toHaveBeenCalled();
  });

  it("多标签检索通过重复 tagIds 查询参数发送真实请求", async () => {
    const firstTagId = "00000000-0000-4000-8000-000000000001";
    const secondTagId = "00000000-0000-4000-8000-000000000002";
    const requestUrls: URL[] = [];
    useMockHandlers(
      getSearchMockHandler(({ request }) => {
        requestUrls.push(new URL(request.url));
        return apiPage(0);
      }),
    );

    await renderPage(`/search?tagIds=${firstTagId}&tagIds=${secondTagId}`, SearchView);

    await waitFor(() => expect(requestUrls).toHaveLength(1));
    const requestUrl = requestUrls[0];
    expect(requestUrl).toBeDefined();
    expect(requestUrl?.search).toContain(`?tagIds=${firstTagId}&tagIds=${secondTagId}`);
    expect(requestUrl?.searchParams.getAll("tagIds")).toEqual([firstTagId, secondTagId]);
    expect(requestUrl?.searchParams.has("tagIds[]")).toBe(false);
  });

  it("加载第二页并对跨页重复 postId 保序去重", async () => {
    searchMock.mockImplementation(({ page }: { page: number }) => {
      if (page === 1) {
        return Promise.resolve({ ...apiPage(1, true, 1), total: 2 });
      }
      return Promise.resolve({
        items: [apiSummary(0), apiSummary(1)],
        page: 2,
        pageSize: 24,
        total: 2,
        hasMore: false,
      });
    });
    const { findByRole, getAllByTestId, getByText } = await renderPage(
      "/search?keyword=海景",
      SearchView,
    );

    await fireEvent.click(await findByRole("button", { name: "加载更多" }));

    await waitFor(() =>
      expect(searchMock).toHaveBeenLastCalledWith(expect.objectContaining({ page: 2 })),
    );
    await waitFor(() => expect(getAllByTestId("post-card")).toHaveLength(2));
    expect(getByText("作品 1")).toBeTruthy();
  });

  it("不在公开热门里的已选标签仍展示胶囊，可单独移除并一键清空全部筛选", async () => {
    const hiddenTagId = "11111111-1111-4111-8111-111111111111";
    searchMock.mockResolvedValue(apiPage(0));
    const { findByTestId, getByLabelText, getByRole, router } = await renderPage(
      `/search?tagIds=${hiddenTagId}&tagNames=${encodeURIComponent("私密标签")}&keyword=海景&type=IMAGE`,
      SearchView,
    );

    const row = await findByTestId("selected-tags");
    expect(row.textContent).toContain("#私密标签");
    expect(getByRole("button", { name: "移除标签 私密标签" })).toBeTruthy();

    await fireEvent.click(getByLabelText("移除标签 私密标签"));
    await waitFor(() => expect(router.currentRoute.value.query.tagIds).toBeUndefined());
    expect(router.currentRoute.value.query.tagNames).toBeUndefined();
    expect(router.currentRoute.value.query.keyword).toBe("海景");

    await fireEvent.click(getByRole("button", { name: "清空筛选" }));
    await waitFor(() => expect(router.currentRoute.value.query.keyword).toBeUndefined());
    expect(router.currentRoute.value.query.type).toBeUndefined();
    expect(router.currentRoute.value.query.tagIds).toBeUndefined();
  });

  it("tagNames 缺失或与 tagIds 数量不匹配时回退显示短 ID", async () => {
    searchMock.mockResolvedValue(apiPage(0));
    const { findByTestId, rerender, router } = await renderPage(
      "/search?tagIds=11111111-1111-4111-8111-111111111111&tagIds=22222222-2222-4222-8222-222222222222&tagNames=只有一个名字",
      SearchView,
    );

    const row = await findByTestId("selected-tags");
    expect(row.textContent).toContain("#11111111");
    expect(row.textContent).toContain("#22222222");
    expect(row.textContent).not.toContain("只有一个名字");

    await router.push(
      "/search?tagIds=11111111-1111-4111-8111-111111111111&tagNames=" +
        encodeURIComponent("私密标签"),
    );
    await waitFor(() =>
      expect(router.currentRoute.value.query.tagIds).toBe("11111111-1111-4111-8111-111111111111"),
    );
    expect((await findByTestId("selected-tags")).textContent).toContain("#私密标签");
    expect(rerender).toBeTruthy();
  });
});
