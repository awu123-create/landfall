import {
  ApiError,
  type AuthUserResp,
  type MyCollectedPostRow,
  type PageResultMyCollectedPostRow,
} from "@landfall/shared";
import {
  getLogoutMockHandler,
  getMyCollectionsMockHandler,
  getUncollectMockHandler,
  useMockHandlers,
} from "@landfall/shared/mocks";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { cleanup, fireEvent, render, waitFor, within } from "@testing-library/vue";
import { createPinia } from "pinia";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { defineComponent } from "vue";
import { createMemoryHistory, createRouter } from "vue-router";
import { AuthAccountMenu, authKeys, handleUnauthorizedAuthError } from "@/features/auth";
import { USER_TOKEN_STORAGE_KEY, useAuthSessionStore } from "@/stores/auth-session";
import CollectionView from "../CollectionView.vue";

const { myCollectionsMock, uncollectMock, logoutMock } = vi.hoisted(() => ({
  myCollectionsMock: vi.fn(),
  uncollectMock: vi.fn(),
  logoutMock: vi.fn(),
}));

vi.mock("@/layouts", () => ({
  AppShell: defineComponent({ name: "AppShell", template: "<div><slot /></div>" }),
}));

function collection(overrides: Partial<MyCollectedPostRow> = {}): MyCollectedPostRow {
  return {
    available: true,
    postId: "post-1",
    title: "在厦门住到了会呼吸的海景民宿",
    content: "推开门就是海",
    postType: "IMAGE",
    createdAt: "2026-12-09T10:00:00Z",
    likeCount: 12,
    collectCount: 3,
    commentCount: 1,
    collectedAt: "2026-12-09T12:00:00Z",
    ...overrides,
  };
}

function page(
  items: MyCollectedPostRow[],
  hasMore = false,
  pageNumber = 1,
): PageResultMyCollectedPostRow {
  return { items, page: pageNumber, pageSize: 20, total: items.length, hasMore };
}

async function renderCollection(authenticated = true) {
  window.localStorage.clear();
  if (authenticated) window.localStorage.setItem(USER_TOKEN_STORAGE_KEY, "tok-collection");
  const pinia = createPinia();
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false }, mutations: { retry: false } },
  });
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: "/", name: "discover", component: { template: "<div />" } },
      { path: "/collections", name: "collections", component: CollectionView },
      { path: "/posts/:postId", name: "post-detail", component: { template: "<div />" } },
      { path: "/me", name: "me", component: { template: "<div />" } },
    ],
  });
  await router.push("/collections");
  await router.isReady();
  const rendered = render(CollectionView, {
    global: { plugins: [pinia, router, [VueQueryPlugin, { queryClient }] as never] },
  });
  return { ...rendered, pinia, queryClient, router };
}

describe("collection view", () => {
  beforeEach(() => {
    vi.stubEnv("VITE_USE_MOCK_FEED", "false");
    myCollectionsMock.mockReset();
    uncollectMock.mockReset();
    logoutMock.mockReset();
    myCollectionsMock.mockResolvedValue(page([]));
    uncollectMock.mockResolvedValue({
      liked: false,
      likeCount: 0,
      collected: false,
      collectCount: 0,
    });
    logoutMock.mockResolvedValue(undefined);
    useMockHandlers(
      getMyCollectionsMockHandler(({ request }) => {
        const searchParams = new URL(request.url).searchParams;
        return myCollectionsMock(
          {
            page: Number(searchParams.get("page") ?? 1),
            pageSize: Number(searchParams.get("pageSize") ?? 20),
          },
          { signal: request.signal },
        );
      }),
      getUncollectMockHandler(({ params }) => uncollectMock(params.postId)),
      getLogoutMockHandler(() => logoutMock()),
    );
  });

  afterEach(() => {
    cleanup();
    vi.clearAllMocks();
    vi.unstubAllEnvs();
    window.localStorage.clear();
  });

  it("游客显示登录引导且不发收藏请求、不弹登录框", async () => {
    const { findByRole, pinia } = await renderCollection(false);

    expect(await findByRole("button", { name: "登录 / 注册" })).toBeTruthy();
    expect(myCollectionsMock).not.toHaveBeenCalled();
    expect(useAuthSessionStore(pinia).isAuthDialogOpen).toBe(false);
  });

  it("无收藏时给出空状态引导", async () => {
    const { findByText } = await renderCollection();

    expect(await findByText(/还没有收藏作品/)).toBeTruthy();
  });

  it("可见收藏展示形态和计数，并可跳转详情", async () => {
    myCollectionsMock.mockResolvedValue(page([collection()]));
    const { findByRole, getByText, router } = await renderCollection();

    await fireEvent.click(
      await findByRole("button", { name: "打开收藏作品：在厦门住到了会呼吸的海景民宿" }),
    );

    expect(getByText(/图文 · 赞 12 · 藏 3 · 评 1/)).toBeTruthy();
    await waitFor(() => expect(router.currentRoute.value.name).toBe("post-detail"));
    expect(router.currentRoute.value.params.postId).toBe("post-1");
  });

  it("不可见收藏显示脱敏灰卡，取消后就地移除且不整表重拉", async () => {
    myCollectionsMock.mockResolvedValue(
      page([collection({ available: false, title: undefined, content: undefined })]),
    );
    const {
      findByTestId,
      getByRole,
      queryByText,
      findByTestId: findEmpty,
    } = await renderCollection();
    const item = await findByTestId("collection-unavailable");
    const row = item.closest("li");
    if (!row) throw new Error("收藏行未渲染");

    expect(item.textContent).toContain("该作品已不可见或已删除");
    expect(queryByText("无标题作品")).toBeNull();
    expect(within(row).queryByText(/赞 .*藏 .*评/)).toBeNull();
    expect(within(row).queryByRole("button", { name: /打开收藏作品/ })).toBeNull();

    await fireEvent.click(getByRole("button", { name: "取消收藏不可见作品：post-1" }));

    expect(await findEmpty("collections-empty")).toBeTruthy();
    expect(uncollectMock).toHaveBeenCalledWith("post-1");
    expect(myCollectionsMock).toHaveBeenCalledTimes(1);
    expect(queryByText("共收藏 0 篇作品")).toBeTruthy();
  });

  it("追加下一页并按 postId 去重", async () => {
    const first = collection();
    const second = collection({ postId: "post-2", title: "第二篇收藏" });
    myCollectionsMock.mockImplementation(({ page: pageNumber }: { page: number }) =>
      Promise.resolve(
        pageNumber === 1
          ? { ...page([first], true, 1), total: 2 }
          : { ...page([first, second], false, 2), total: 2 },
      ),
    );
    const { findByRole, getAllByTestId, getByText } = await renderCollection();

    await fireEvent.click(await findByRole("button", { name: "加载更多" }));

    await waitFor(() =>
      expect(myCollectionsMock).toHaveBeenLastCalledWith(
        { page: 2, pageSize: 20 },
        { signal: expect.anything() },
      ),
    );
    await waitFor(() => expect(getAllByTestId("collection-item")).toHaveLength(2));
    expect(getByText("第二篇收藏")).toBeTruthy();
  });

  it("退出登录后回发现页且不重拉无令牌收藏、不弹登录框", async () => {
    window.localStorage.clear();
    window.localStorage.setItem(USER_TOKEN_STORAGE_KEY, "tok-collection-logout");
    const pinia = createPinia();
    const authSession = useAuthSessionStore(pinia);
    const queryClient = new QueryClient({
      defaultOptions: { queries: { retry: false }, mutations: { retry: false } },
    });
    const user: AuthUserResp = {
      userId: "user-1",
      username: "collector",
      email: "collector@example.test",
      nickname: "收藏用户",
      bio: "",
      status: "NORMAL",
      roles: ["ROLE_USER"],
      permissions: [],
    };
    queryClient.setQueryData(authKeys.me(), user);
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: "/", name: "discover", component: { template: "<div />" } },
        { path: "/collections", name: "collections", component: CollectionView },
        { path: "/me", name: "me", component: { template: "<div />" } },
      ],
    });
    await router.push("/collections");
    await router.isReady();
    myCollectionsMock.mockImplementation(() => {
      if (!authSession.token) {
        const error = new ApiError({ code: 20001, message: "未登录", httpStatus: 401 });
        handleUnauthorizedAuthError(error, authSession, queryClient);
        return Promise.reject(error);
      }
      return Promise.resolve(page([collection()]));
    });
    const Harness = defineComponent({
      components: { AuthAccountMenu, CollectionView },
      template: "<div><AuthAccountMenu /><CollectionView /></div>",
    });
    const { findByText, getByRole } = render(Harness, {
      global: { plugins: [pinia, router, [VueQueryPlugin, { queryClient }] as never] },
    });
    expect(await findByText("在厦门住到了会呼吸的海景民宿")).toBeTruthy();
    expect(myCollectionsMock).toHaveBeenCalledTimes(1);

    await fireEvent.click(getByRole("button", { name: "退出登录" }));

    await waitFor(() => expect(router.currentRoute.value.name).toBe("discover"));
    await new Promise((resolve) => setTimeout(resolve, 20));
    expect(authSession.token).toBeNull();
    expect(myCollectionsMock).toHaveBeenCalledTimes(1);
    expect(authSession.isAuthDialogOpen).toBe(false);
  });
});
