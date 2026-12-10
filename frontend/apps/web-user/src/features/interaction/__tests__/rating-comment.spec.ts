import type { PageResultCommentItemResp } from "@landfall/shared";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { cleanup, fireEvent, render, waitFor } from "@testing-library/vue";
import { createPinia } from "pinia";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { USER_TOKEN_STORAGE_KEY, useAuthSessionStore } from "@/stores/auth-session";
import { CommentPanel, RatingBox } from "../index";

const { ratingStateMock, rateMock, listCommentsMock, createCommentMock, deleteCommentMock } =
  vi.hoisted(() => ({
    ratingStateMock: vi.fn(),
    rateMock: vi.fn(),
    listCommentsMock: vi.fn(),
    createCommentMock: vi.fn(),
    deleteCommentMock: vi.fn(),
  }));

vi.mock("@landfall/shared", async (importOriginal) => {
  const actual = await importOriginal<typeof import("@landfall/shared")>();
  return {
    ...actual,
    ratingState: ratingStateMock,
    rate: rateMock,
    listComments: listCommentsMock,
    createComment: createCommentMock,
    deleteComment: deleteCommentMock,
  };
});

vi.mock("@/features/auth", () => ({
  useCurrentUserQuery: () => ({ data: { value: { userId: "viewer-1" } } }),
}));

const POST_ID = "019ac0d6-d400-7000-8000-000000000001";

function emptyPage(): PageResultCommentItemResp {
  return { items: [], page: 1, pageSize: 20, total: 0, hasMore: false };
}

function renderComponent(component: unknown) {
  const pinia = createPinia();
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false }, mutations: { retry: false } },
  });
  const rendered = render(component as never, {
    props: { postId: POST_ID, postRatingAvg: 4.2, postRatingCount: 12 } as never,
    global: { plugins: [pinia, [VueQueryPlugin, { queryClient }]] },
  });
  return { ...rendered, pinia };
}

describe("rating box and comment panel", () => {
  beforeEach(() => {
    window.localStorage.clear();
    vi.clearAllMocks();
    vi.stubEnv("VITE_USE_MOCK_FEED", "false");
    ratingStateMock.mockResolvedValue({ avg: 4.2, count: 12, myScore: null });
    listCommentsMock.mockResolvedValue(emptyPage());
  });

  afterEach(() => {
    cleanup();
  });

  it("引导游客登录而不是直接打分", async () => {
    const { getByRole, pinia } = renderComponent(RatingBox);
    const star = await waitFor(() => getByRole("button", { name: "打 5 星" }));

    await fireEvent.click(star);

    const authSession = useAuthSessionStore(pinia);
    expect(authSession.isAuthDialogOpen).toBe(true);
    expect(authSession.authNotice).toBe("登录后即可评分");
    expect(rateMock).not.toHaveBeenCalled();
  });

  it("登录后打分并就地刷新均分与我的评分", async () => {
    rateMock.mockResolvedValue({ avg: 4.5, count: 13, myScore: 5 });
    window.localStorage.setItem(USER_TOKEN_STORAGE_KEY, "tok-1");

    const { getByRole, findByText } = renderComponent(RatingBox);
    const star = await waitFor(() => getByRole("button", { name: "打 5 星" }));

    await fireEvent.click(star);

    await waitFor(() => expect(rateMock).toHaveBeenCalledWith(POST_ID, { score: 5 }));
    expect(await findByText("4.5 分（13 人评）")).toBeTruthy();
    expect(await findByText("已评 5 星")).toBeTruthy();
  });

  it("评论列表渲染一级评论并展示回复数", async () => {
    listCommentsMock.mockResolvedValue({
      items: [
        {
          commentId: "c-1",
          postId: POST_ID,
          userId: "u-1",
          nickname: "阿屿",
          avatarUrl: null,
          content: "第二张的光太好了",
          createdAt: "2026-12-09T10:00:00Z",
          rootId: null,
          replyToNickname: null,
          replyCount: 3,
          replies: [],
        },
      ],
      page: 1,
      pageSize: 20,
      total: 1,
      hasMore: false,
    });

    const { findByText, getByRole } = renderComponent(CommentPanel);

    expect(await findByText("第二张的光太好了")).toBeTruthy();
    expect(getByRole("button", { name: "展开 3 条回复" })).toBeTruthy();
  });

  it("游客点击发布时拉起登录框", async () => {
    const { getByLabelText, getByRole, pinia } = renderComponent(CommentPanel);
    const textarea = await waitFor(() => getByLabelText("评论内容"));

    await fireEvent.update(textarea, "写一条评论");
    await fireEvent.click(getByRole("button", { name: "发布" }));

    const authSession = useAuthSessionStore(pinia);
    expect(authSession.isAuthDialogOpen).toBe(true);
    expect(createCommentMock).not.toHaveBeenCalled();
  });
});
