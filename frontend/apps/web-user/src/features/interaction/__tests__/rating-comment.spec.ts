import type { CommentItemResp, PageResultCommentItemResp } from "@landfall/shared";
import {
  getCreateCommentMockHandler,
  getDeleteCommentMockHandler,
  getLikeCommentMockHandler,
  getListCommentsMockHandler,
  getRateMockHandler,
  getReportCommentMockHandler,
  getUnlikeCommentMockHandler,
  getRatingStateMockHandler,
  mockError,
  useMockHandlers,
} from "@landfall/shared/mocks";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { cleanup, fireEvent, render, waitFor } from "@testing-library/vue";
import { http } from "msw";
import { createPinia } from "pinia";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { USER_TOKEN_STORAGE_KEY, useAuthSessionStore } from "@/stores/auth-session";
import { CommentPanel, RatingBox } from "../index";

const {
  ratingStateMock,
  rateMock,
  listCommentsMock,
  createCommentMock,
  deleteCommentMock,
  likeCommentMock,
  unlikeCommentMock,
  reportCommentMock,
  currentUserData,
  currentUserSuccess,
} = vi.hoisted(() => ({
  ratingStateMock: vi.fn(),
  rateMock: vi.fn(),
  listCommentsMock: vi.fn(),
  createCommentMock: vi.fn(),
  deleteCommentMock: vi.fn(),
  likeCommentMock: vi.fn(),
  unlikeCommentMock: vi.fn(),
  reportCommentMock: vi.fn(),
  currentUserData: { value: { userId: "viewer-1" } } as {
    value: { userId?: string } | undefined;
  },
  currentUserSuccess: { value: true } as { value: boolean },
}));

vi.mock("@/features/auth", () => ({
  useCurrentUserQuery: () => ({ data: currentUserData, isSuccess: currentUserSuccess }),
}));

const POST_ID = "019ac0d6-d400-7000-8000-000000000001";

function emptyPage(): PageResultCommentItemResp {
  return { items: [], page: 1, pageSize: 20, total: 0, hasMore: false };
}

function rootComment(overrides: Partial<CommentItemResp> = {}): CommentItemResp {
  return {
    commentId: "c-1",
    postId: POST_ID,
    userId: "u-1",
    nickname: "阿屿",
    content: "第二张的光太好了",
    createdAt: "2026-12-09T10:00:00Z",
    replyCount: 0,
    likeCount: 0,
    liked: false,
    replies: [],
    ...overrides,
  };
}

function reply(
  commentId: string,
  content: string,
  overrides: Partial<CommentItemResp> = {},
): CommentItemResp {
  return {
    commentId,
    postId: POST_ID,
    rootId: "c-1",
    userId: "u-2",
    nickname: "阿岚",
    content,
    createdAt: "2026-12-09T11:00:00Z",
    replyCount: 0,
    likeCount: 0,
    liked: false,
    ...overrides,
  };
}

function commentPage(
  items: CommentItemResp[],
  hasMore = false,
  page = 1,
): PageResultCommentItemResp {
  return { items, page, pageSize: 20, total: items.length, hasMore };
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
  return { ...rendered, pinia, queryClient };
}

describe("rating box and comment panel", () => {
  beforeEach(() => {
    window.localStorage.clear();
    for (const mock of [
      ratingStateMock,
      rateMock,
      listCommentsMock,
      createCommentMock,
      deleteCommentMock,
      likeCommentMock,
      unlikeCommentMock,
      reportCommentMock,
    ]) {
      mock.mockReset();
    }
    currentUserData.value = { userId: "viewer-1" };
    currentUserSuccess.value = true;
    vi.stubEnv("VITE_USE_MOCK_FEED", "false");
    ratingStateMock.mockResolvedValue({ avg: 4.2, count: 12, myScore: null });
    listCommentsMock.mockResolvedValue(emptyPage());
    createCommentMock.mockResolvedValue(rootComment({ commentId: "new-comment" }));
    deleteCommentMock.mockResolvedValue(undefined);
    likeCommentMock.mockResolvedValue({ likeCount: 1, liked: true });
    unlikeCommentMock.mockResolvedValue({ likeCount: 0, liked: false });
    reportCommentMock.mockResolvedValue(undefined);
    useMockHandlers(
      getRatingStateMockHandler(({ params }) => ratingStateMock(params.postId)),
      getRateMockHandler(async ({ params, request }) =>
        rateMock(params.postId, await request.json()),
      ),
      getListCommentsMockHandler(({ params, request }) => {
        const searchParams = new URL(request.url).searchParams;
        const rootId = searchParams.get("rootId");
        const sort = searchParams.get("sort");
        return listCommentsMock(params.postId, {
          page: Number(searchParams.get("page") ?? 1),
          pageSize: Number(searchParams.get("pageSize") ?? 20),
          ...(sort ? { sort } : {}),
          ...(rootId ? { rootId } : {}),
        });
      }),
      getCreateCommentMockHandler(async ({ params, request }) =>
        createCommentMock(params.postId, await request.json()),
      ),
      getDeleteCommentMockHandler(({ params }) => deleteCommentMock(params.commentId)),
      getLikeCommentMockHandler(({ params }) => likeCommentMock(params.commentId)),
      getUnlikeCommentMockHandler(({ params }) => unlikeCommentMock(params.commentId)),
      getReportCommentMockHandler(async ({ params, request }) =>
        reportCommentMock(params.commentId, await request.json()),
      ),
    );
  });

  afterEach(() => {
    cleanup();
    vi.unstubAllEnvs();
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

  it("挂载只读取一级评论，不发空 rootId 请求", async () => {
    listCommentsMock.mockResolvedValue(commentPage([rootComment({ replyCount: 3 })]));

    const { findByText, getByRole } = renderComponent(CommentPanel);

    expect(await findByText("第二张的光太好了")).toBeTruthy();
    expect(getByRole("button", { name: "展开 3 条回复" })).toBeTruthy();
    expect(listCommentsMock).toHaveBeenCalledWith(POST_ID, {
      page: 1,
      pageSize: 20,
      sort: "LATEST",
    });
    expect(listCommentsMock).not.toHaveBeenCalledWith(
      POST_ID,
      expect.objectContaining({ rootId: "" }),
    );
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

  it("展开回复替换预览且可追加、回复和删除二级评论", async () => {
    window.localStorage.setItem(USER_TOKEN_STORAGE_KEY, "tok-1");
    const previews = [reply("r-1", "回复一"), reply("r-2", "回复二", { userId: "viewer-1" })];
    const fullFirstPage = [...previews, reply("r-3", "回复三", { nickname: "小满" })];
    listCommentsMock.mockImplementation(
      (_postId: string, params: { rootId?: string; page?: number }) => {
        if (params.rootId === "c-1") {
          return Promise.resolve(
            params.page === 2
              ? commentPage([reply("r-4", "回复四")], false, 2)
              : commentPage(fullFirstPage, true, 1),
          );
        }
        return Promise.resolve(
          commentPage([rootComment({ replyCount: 4, replies: previews })], false, params.page ?? 1),
        );
      },
    );
    const { findByRole, getAllByText, getByRole, getByLabelText, findByText, queryByText } =
      renderComponent(CommentPanel);

    await fireEvent.click(await findByRole("button", { name: "展开 4 条回复" }));
    await waitFor(() =>
      expect(listCommentsMock).toHaveBeenCalledWith(POST_ID, {
        rootId: "c-1",
        page: 1,
        pageSize: 20,
      }),
    );
    await waitFor(() => expect(getAllByText("回复一")).toHaveLength(1));
    expect(getAllByText("回复二")).toHaveLength(1);
    expect(await findByText("回复三")).toBeTruthy();

    await fireEvent.click(getByRole("button", { name: "展开更多回复" }));
    expect(await findByText("回复四")).toBeTruthy();
    expect(listCommentsMock).toHaveBeenCalledWith(POST_ID, {
      rootId: "c-1",
      page: 2,
      pageSize: 20,
    });

    await fireEvent.click(getByRole("button", { name: "删除 阿岚 的回复：回复二" }));
    await waitFor(() => expect(deleteCommentMock).toHaveBeenCalledWith("r-2"));

    await fireEvent.click(getByRole("button", { name: "回复 小满" }));
    await fireEvent.update(getByLabelText("评论内容"), "我也这样觉得");
    await fireEvent.click(getByRole("button", { name: "发布" }));

    await waitFor(() =>
      expect(createCommentMock).toHaveBeenCalledWith(POST_ID, {
        parentId: "r-3",
        content: "我也这样觉得",
      }),
    );
    const collapseButton = getByRole("button", { name: "收起回复" });
    expect(collapseButton).toBeTruthy();
    const lastReplyNode = await findByText("回复四");
    expect(
      lastReplyNode.compareDocumentPosition(collapseButton) & Node.DOCUMENT_POSITION_FOLLOWING,
    ).toBeTruthy();

    await fireEvent.click(collapseButton);
    await waitFor(() => expect(queryByText("回复四")).toBeNull());
    expect(queryByText("回复一")).toBeNull();
    expect(getByRole("button", { name: "展开 4 条回复" })).toBeTruthy();
  });

  it("一级评论支持加载更多并按 commentId 去重", async () => {
    const first = rootComment();
    const second = rootComment({ commentId: "c-2", content: "第二条一级评论" });
    listCommentsMock.mockImplementation((_postId: string, params: { page?: number }) =>
      Promise.resolve(
        params.page === 2 ? commentPage([first, second], false, 2) : commentPage([first], true, 1),
      ),
    );
    const { findByRole, getAllByTestId, findByText } = renderComponent(CommentPanel);

    await fireEvent.click(await findByRole("button", { name: "加载更多评论" }));

    expect(await findByText("第二条一级评论")).toBeTruthy();
    await waitFor(() => expect(getAllByTestId("comment-item")).toHaveLength(2));
    expect(listCommentsMock).toHaveBeenLastCalledWith(POST_ID, {
      page: 2,
      pageSize: 20,
      sort: "LATEST",
    });
  });

  it("回复目标不可用时展示友好提示", async () => {
    window.localStorage.setItem(USER_TOKEN_STORAGE_KEY, "tok-1");
    listCommentsMock.mockResolvedValue(commentPage([rootComment()]));
    useMockHandlers(
      http.post(`*/api/v1/posts/${POST_ID}/comments`, () => mockError(400, 40003, "unavailable")),
    );
    const { findByRole, getByLabelText, getByRole, findByText } = renderComponent(CommentPanel);

    await fireEvent.click(await findByRole("button", { name: "回复 阿屿" }));
    await fireEvent.update(getByLabelText("评论内容"), "回复内容");
    await fireEvent.click(getByRole("button", { name: "发布" }));

    expect(await findByText("该评论不可回复或已被删除")).toBeTruthy();
  });

  it("二级回复可点赞与按预设原因举报，成功回执在表单收起后仍可见", async () => {
    window.localStorage.setItem(USER_TOKEN_STORAGE_KEY, "tok-1");
    const previews = [
      reply("r-1", "回复一", { likeCount: 0, liked: false }),
      reply("r-2", "回复二", { userId: "viewer-1" }),
    ];
    listCommentsMock.mockImplementation((_postId: string, params: { rootId?: string }) =>
      Promise.resolve(
        commentPage(params.rootId ? previews : [rootComment({ replyCount: 2, replies: previews })]),
      ),
    );
    const { findAllByRole, findByTestId, findByRole, getByRole, queryByTestId } =
      renderComponent(CommentPanel);

    expect(await findByTestId("comment-panel")).toBeTruthy();
    await fireEvent.click(await findByRole("button", { name: "展开 2 条回复" }));
    const replyLikes = await findAllByRole("button", { name: "点赞评论 阿岚" });
    const firstReplyLike = replyLikes[0];
    expect(firstReplyLike).toBeTruthy();
    if (firstReplyLike) {
      await fireEvent.click(firstReplyLike);
    }
    await waitFor(() => expect(likeCommentMock).toHaveBeenCalledWith("r-1"));

    await fireEvent.click(getByRole("button", { name: "举报 阿岚 的评论" }));
    expect(getByRole("button", { name: "提交举报" })).toHaveProperty("disabled", true);
    await fireEvent.click(getByRole("radio", { name: "垃圾广告" }));
    await fireEvent.click(getByRole("button", { name: "提交举报" }));

    await waitFor(() =>
      expect(reportCommentMock).toHaveBeenCalledWith("r-1", { reason: "垃圾广告" }),
    );
    expect(queryByTestId("report-form")).toBeNull();
    expect((await findByTestId("report-feedback")).textContent).toContain("已收到举报");
    expect(getByRole("button", { name: "举报 阿岚 的评论" })).toBeTruthy();
  });

  it("举报选择其他说明时必须填写补充说明", async () => {
    window.localStorage.setItem(USER_TOKEN_STORAGE_KEY, "tok-1");
    listCommentsMock.mockResolvedValue(commentPage([rootComment()]));
    const { findByRole, getByRole, getByLabelText } = renderComponent(CommentPanel);

    await fireEvent.click(await findByRole("button", { name: "举报 阿屿 的评论" }));
    await fireEvent.click(getByRole("radio", { name: "其他说明" }));

    const submit = getByRole("button", { name: "提交举报" });
    expect(submit).toHaveProperty("disabled", true);
    await fireEvent.update(getByLabelText("举报补充说明"), "冒充他人发布广告");
    expect(submit).toHaveProperty("disabled", false);
    await fireEvent.click(submit);

    await waitFor(() =>
      expect(reportCommentMock).toHaveBeenCalledWith("c-1", { reason: "冒充他人发布广告" }),
    );
  });

  it("auth/me 返回前暂隐删除与举报，返回后按身份区分", async () => {
    window.localStorage.setItem(USER_TOKEN_STORAGE_KEY, "tok-1");
    listCommentsMock.mockResolvedValue(
      commentPage([
        rootComment(),
        rootComment({
          commentId: "c-2",
          userId: "viewer-1",
          nickname: "阿屿本人",
          content: "我自己写的评论",
        }),
      ]),
    );
    currentUserData.value = undefined;
    currentUserSuccess.value = false;
    const first = renderComponent(CommentPanel);

    expect(await first.findByText("第二张的光太好了")).toBeTruthy();
    expect(first.queryByRole("button", { name: "举报 阿屿 的评论" })).toBeNull();
    expect(first.queryByRole("button", { name: /删除/ })).toBeNull();
    first.unmount();

    currentUserData.value = { userId: "viewer-1" };
    currentUserSuccess.value = true;
    const second = renderComponent(CommentPanel);
    expect(await second.findByRole("button", { name: "举报 阿屿 的评论" })).toBeTruthy();
    expect(second.getByRole("button", { name: /删除 阿屿本人 的评论/ })).toBeTruthy();
  });

  it("游客在 /auth/me 未返回时仍能看到举报按钮并拉起登录框", async () => {
    currentUserData.value = undefined;
    currentUserSuccess.value = false;
    listCommentsMock.mockResolvedValue(commentPage([rootComment()]));
    const { findByRole, pinia } = renderComponent(CommentPanel);

    await fireEvent.click(await findByRole("button", { name: "举报 阿屿 的评论" }));

    const authSession = useAuthSessionStore(pinia);
    expect(authSession.isAuthDialogOpen).toBe(true);
    expect(reportCommentMock).not.toHaveBeenCalled();
  });

  it("切帖后迟到的创建响应不清空新草稿，也不重复拉取新帖评论", async () => {
    window.localStorage.setItem(USER_TOKEN_STORAGE_KEY, "tok-1");
    const nextPostId = "019ac0d6-d400-7000-8000-000000000002";
    listCommentsMock.mockResolvedValue(commentPage([rootComment()]));
    const deferred: { resolve?: (value: CommentItemResp) => void } = {};
    createCommentMock.mockImplementation(
      () =>
        new Promise<CommentItemResp>((resolve) => {
          deferred.resolve = resolve;
        }),
    );
    const { findByLabelText, getByRole, rerender } = renderComponent(CommentPanel);

    await fireEvent.update(await findByLabelText("评论内容"), "旧帖评论");
    await fireEvent.click(getByRole("button", { name: "发布" }));
    await waitFor(() => expect(createCommentMock).toHaveBeenCalledTimes(1));

    await rerender({ postId: nextPostId });
    const nextTextarea = (await findByLabelText("评论内容")) as HTMLTextAreaElement;
    await fireEvent.update(nextTextarea, "新帖草稿");
    const nextPostCallsBefore = listCommentsMock.mock.calls.filter(
      ([postId]) => postId === nextPostId,
    ).length;

    deferred.resolve?.(rootComment({ commentId: "late-comment" }));
    await waitFor(() => expect(createCommentMock).toHaveBeenCalledTimes(1));
    await waitFor(() =>
      expect(getByRole("button", { name: "发布" })).toHaveProperty("disabled", false),
    );

    expect(nextTextarea.value).toBe("新帖草稿");
    // 迟到响应只失效发起时的那篇作品：不得触发新帖评论的重复拉取。
    expect(listCommentsMock.mock.calls.filter(([postId]) => postId === nextPostId).length).toBe(
      nextPostCallsBefore,
    );
  });

  it("切换作品时收起举报表单并清空回执", async () => {
    window.localStorage.setItem(USER_TOKEN_STORAGE_KEY, "tok-1");
    listCommentsMock.mockResolvedValue(commentPage([rootComment()]));
    const { findByRole, findByText, queryByTestId, rerender } = renderComponent(CommentPanel);

    await fireEvent.click(await findByRole("button", { name: "举报 阿屿 的评论" }));
    expect(await findByText("举报 @阿屿 的评论")).toBeTruthy();

    await rerender({ postId: "019ac0d6-d400-7000-8000-000000000002" });
    await waitFor(() => expect(queryByTestId("report-form")).toBeNull());
  });
});
