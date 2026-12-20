import type { PostInteractionStateResp } from "@landfall/shared";
import {
  getCollectMockHandler,
  getInteractionStateMockHandler,
  getLikeMockHandler,
  getUncollectMockHandler,
  getUnlikeMockHandler,
  useMockHandlers,
} from "@landfall/shared/mocks";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { cleanup, fireEvent, render, waitFor } from "@testing-library/vue";
import { createPinia } from "pinia";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { USER_TOKEN_STORAGE_KEY, useAuthSessionStore } from "@/stores/auth-session";
import { ActionBar } from "../index";

const { interactionStateMock, likeMock, unlikeMock, collectMock, uncollectMock } = vi.hoisted(
  () => ({
    interactionStateMock: vi.fn(),
    likeMock: vi.fn(),
    unlikeMock: vi.fn(),
    collectMock: vi.fn(),
    uncollectMock: vi.fn(),
  }),
);

const POST_ID = "019ac0d6-d400-7000-8000-000000000001";

function createState(overrides: Partial<PostInteractionStateResp> = {}): PostInteractionStateResp {
  return { liked: false, likeCount: 4, collected: false, collectCount: 2, ...overrides };
}

function renderActionBar() {
  const pinia = createPinia();
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false }, mutations: { retry: false } },
  });
  const rendered = render(ActionBar, {
    props: { postId: POST_ID },
    global: { plugins: [pinia, [VueQueryPlugin, { queryClient }]] },
  });
  return { ...rendered, pinia };
}

describe("post action bar", () => {
  beforeEach(() => {
    window.localStorage.clear();
    vi.clearAllMocks();
    // 组件测试验证真实接口分支：关掉演示数据开关，走被桩替换的请求函数。
    vi.stubEnv("VITE_USE_MOCK_FEED", "false");
    useMockHandlers(
      getInteractionStateMockHandler(({ params }) => interactionStateMock(params.postId)),
      getLikeMockHandler(({ params }) => likeMock(params.postId)),
      getUnlikeMockHandler(({ params }) => unlikeMock(params.postId)),
      getCollectMockHandler(({ params }) => collectMock(params.postId)),
      getUncollectMockHandler(({ params }) => uncollectMock(params.postId)),
    );
  });

  afterEach(() => {
    cleanup();
  });

  it("shows the persisted counts for a guest without writing", async () => {
    interactionStateMock.mockResolvedValueOnce(createState());

    const { getByRole } = renderActionBar();
    const likeButton = await waitFor(() => getByRole("button", { name: "点赞" }));

    await waitFor(() => {
      expect(likeButton.textContent).toContain("4");
      expect(getByRole("button", { name: "收藏" }).textContent).toContain("2");
    });
  });

  it("opens the auth dialog instead of calling the API when a guest clicks 点赞", async () => {
    interactionStateMock.mockResolvedValueOnce(createState());

    const { getByRole, pinia } = renderActionBar();
    const likeButton = await waitFor(() => getByRole("button", { name: "点赞" }));

    await fireEvent.click(likeButton);

    const authSession = useAuthSessionStore(pinia);
    expect(authSession.isAuthDialogOpen).toBe(true);
    expect(authSession.authNotice).toBe("登录后即可点赞");
    expect(likeMock).not.toHaveBeenCalled();
  });

  it("likes the post when logged in and refreshes the button and count in place", async () => {
    interactionStateMock.mockResolvedValueOnce(createState());
    likeMock.mockResolvedValueOnce(createState({ liked: true, likeCount: 5 }));
    window.localStorage.setItem(USER_TOKEN_STORAGE_KEY, "tok-1");

    const { getByRole, findByRole } = renderActionBar();
    const likeButton = await waitFor(() => getByRole("button", { name: "点赞" }));

    await fireEvent.click(likeButton);

    await waitFor(() => {
      expect(likeMock).toHaveBeenCalledWith(POST_ID);
    });
    const toggled = await findByRole("button", { name: "取消点赞" });
    expect(toggled.textContent).toContain("5");
  });

  it("collects the post when logged in", async () => {
    interactionStateMock.mockResolvedValueOnce(createState());
    collectMock.mockResolvedValueOnce(createState({ collected: true, collectCount: 3 }));
    window.localStorage.setItem(USER_TOKEN_STORAGE_KEY, "tok-1");

    const { getByRole, findByRole } = renderActionBar();
    const collectButton = await waitFor(() => getByRole("button", { name: "收藏" }));

    await fireEvent.click(collectButton);

    await waitFor(() => {
      expect(collectMock).toHaveBeenCalledWith(POST_ID);
    });
    const toggled = await findByRole("button", { name: "取消收藏" });
    expect(toggled.textContent).toContain("3");
  });
});
