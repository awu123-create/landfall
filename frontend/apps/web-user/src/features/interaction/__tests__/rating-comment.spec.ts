import type { CommentItemResp, PageResultCommentItemResp } from "@landfall/shared";
import {
  getCreateCommentMockHandler,
  getDeleteCommentMockHandler,
  getListCommentsMockHandler,
  getLikeCommentMockHandler,
  getMeMockHandler,
  getRateMockHandler,
  getRatingStateMockHandler,
  getReportCommentMockHandler,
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
import { interactionKeys } from "../queries";
import { mockComments, mockCreateComment, mockDeleteComment } from "../mock-interaction";

const {
  ratingStateMock,
  rateMock,
  listCommentsMock,
  createCommentMock,
  deleteCommentMock,
  currentUserMock,
  likeCommentMock,
  reportCommentMock,
} = vi.hoisted(() => ({
  ratingStateMock: vi.fn(),
  rateMock: vi.fn(),
  listCommentsMock: vi.fn(),
  createCommentMock: vi.fn(),
  deleteCommentMock: vi.fn(),
  currentUserMock: vi.fn(),
  likeCommentMock: vi.fn(),
  reportCommentMock: vi.fn(),
}));

const POST_ID = "019ac0d6-d400-7000-8000-000000000001";
const OTHER_POST_ID = "019ac0d6-d400-7000-8000-000000000002";

function authUser(userId = "viewer-1") {
  return {
    userId,
    username: "viewer",
    nickname: "当前用户",
    email: "viewer@example.com",
    bio: "",
    permissions: [],
    roles: [],
    status: "ACTIVE" as const,
  };
}

function deferred<T>() {
  let resolve!: (value: T) => void;
  let reject!: (reason?: unknown) => void;
  const promise = new Promise<T>((resolvePromise, rejectPromise) => {
    resolve = resolvePromise;
    reject = rejectPromise;
  });
  return { promise, resolve, reject };
}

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
      currentUserMock,
      likeCommentMock,
      reportCommentMock,
    ]) {
      mock.mockReset();
    }
    vi.stubEnv("VITE_USE_MOCK_FEED", "false");
    ratingStateMock.mockResolvedValue({ avg: 4.2, count: 12, myScore: null });
    listCommentsMock.mockResolvedValue(emptyPage());
    createCommentMock.mockResolvedValue(rootComment({ commentId: "new-comment" }));
    deleteCommentMock.mockResolvedValue(undefined);
    currentUserMock.mockResolvedValue(authUser());
    likeCommentMock.mockResolvedValue({ liked: true, likeCount: 1 });
    reportCommentMock.mockResolvedValue(undefined);
    useMockHandlers(
      getMeMockHandler(() => currentUserMock()),
      getLikeCommentMockHandler(({ params }) => likeCommentMock(params.commentId)),
      getReportCommentMockHandler(async ({ params, request }) =>
        reportCommentMock(params.commentId, await request.json()),
      ),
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
    const { findByRole, getAllByText, getByRole, getByLabelText, findByText } =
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
    expect(getByRole("button", { name: "收起回复" })).toBeTruthy();
  });

  it("已登录但 /auth/me 未成功返回前隐藏举报与删除", async () => {
    window.localStorage.setItem(USER_TOKEN_STORAGE_KEY, "tok-1");
    const me = deferred<ReturnType<typeof authUser>>();
    currentUserMock.mockReturnValue(me.promise);
    listCommentsMock.mockResolvedValue(
      commentPage([
        rootComment({ userId: "viewer-1", nickname: "当前用户" }),
        rootComment({ commentId: "c-2", nickname: "阿屿", content: "另一条评论" }),
      ]),
    );
    const { findByText, queryByRole, findByRole } = renderComponent(CommentPanel);

    await findByText("另一条评论");
    expect(queryByRole("button", { name: /删除 .* 的评论/ })).toBeNull();
    expect(queryByRole("button", { name: /举报 .* 的评论/ })).toBeNull();

    me.resolve(authUser());
    expect(await findByRole("button", { name: "举报 阿屿 的评论" })).toBeTruthy();
    expect(
      await findByRole("button", { name: "删除 当前用户 的评论：第二张的光太好了" }),
    ).toBeTruthy();
  });

  it("二级回复可点赞并用预设原因举报，成功后收起表单且保留提示", async () => {
    window.localStorage.setItem(USER_TOKEN_STORAGE_KEY, "tok-1");
    listCommentsMock.mockResolvedValue(
      commentPage([rootComment({ replyCount: 1, replies: [reply("r-1", "回复一")] })]),
    );
    const { findByRole, getByRole, findByText, queryByLabelText, queryByTestId } =
      renderComponent(CommentPanel);

    await fireEvent.click(await findByRole("button", { name: "点赞评论 阿岚" }));
    await waitFor(() => expect(likeCommentMock).toHaveBeenCalledWith("r-1"));

    await fireEvent.click(getByRole("button", { name: "举报 阿岚 的回复" }));
    await fireEvent.click(getByRole("button", { name: "其他说明" }));
    expect(queryByLabelText("举报原因")).not.toBeNull();
    await fireEvent.click(getByRole("button", { name: "不友善言论" }));
    expect(queryByLabelText("举报原因")).toBeNull();
    await fireEvent.click(getByRole("button", { name: "提交举报" }));

    await waitFor(() =>
      expect(reportCommentMock).toHaveBeenCalledWith("r-1", { reason: "不友善言论" }),
    );
    expect(await findByText("已收到举报，管理员会尽快处理")).toBeTruthy();
    expect(queryByTestId("report-form")).toBeNull();
  });

  it("切帖后旧创建响应不清新草稿，也不失效新帖评论缓存", async () => {
    window.localStorage.setItem(USER_TOKEN_STORAGE_KEY, "tok-1");
    const created = deferred<CommentItemResp>();
    createCommentMock.mockReturnValue(created.promise);
    const { getByLabelText, getByRole, rerender, queryClient } = renderComponent(CommentPanel);
    await fireEvent.update(getByLabelText("评论内容"), "旧帖草稿");
    await fireEvent.click(getByRole("button", { name: "发布" }));
    await waitFor(() => expect(createCommentMock).toHaveBeenCalled());

    await rerender({ postId: OTHER_POST_ID, postRatingAvg: 4.2, postRatingCount: 12 });
    const textarea = getByLabelText("评论内容") as HTMLTextAreaElement;
    expect(textarea.value).toBe("");
    await fireEvent.update(textarea, "新帖草稿");
    created.resolve(rootComment({ commentId: "late-comment" }));
    await waitFor(() =>
      expect(queryClient.getQueryState(interactionKeys.rootComments(POST_ID))?.isInvalidated).toBe(
        true,
      ),
    );

    expect(textarea.value).toBe("新帖草稿");
    expect(
      queryClient.getQueryState(interactionKeys.rootComments(OTHER_POST_ID))?.isInvalidated,
    ).toBe(false);
  });

  it("切号后旧举报响应不关闭新表单、不显示旧反馈，也不禁用新提交", async () => {
    window.localStorage.setItem(USER_TOKEN_STORAGE_KEY, "tok-1");
    const reported = deferred<void>();
    reportCommentMock.mockReturnValue(reported.promise);
    listCommentsMock.mockResolvedValue(commentPage([rootComment()]));
    const { findByRole, getByRole, pinia, queryByText, queryByTestId } =
      renderComponent(CommentPanel);

    await fireEvent.click(await findByRole("button", { name: "举报 阿屿 的评论" }));
    await fireEvent.click(getByRole("button", { name: "垃圾广告" }));
    await fireEvent.click(getByRole("button", { name: "提交举报" }));
    await waitFor(() => expect(reportCommentMock).toHaveBeenCalled());

    useAuthSessionStore(pinia).setToken("tok-2");
    await fireEvent.click(getByRole("button", { name: "举报 阿屿 的评论" }));
    await fireEvent.click(getByRole("button", { name: "违法违规" }));
    const newSubmit = getByRole("button", { name: "提交举报" }) as HTMLButtonElement;
    expect(newSubmit.disabled).toBe(false);

    const requestCountBeforeLateResponse = listCommentsMock.mock.calls.length;
    reported.resolve();
    await waitFor(() =>
      expect(listCommentsMock.mock.calls.length).toBeGreaterThan(requestCountBeforeLateResponse),
    );
    expect(queryByText("已收到举报，管理员会尽快处理")).toBeNull();
    expect(queryByTestId("report-form")).not.toBeNull();
    expect(newSubmit.disabled).toBe(false);
  });

  it("演示模式回复递增父级计数、提供两条预览，删除后递减", () => {
    const postId = "mock-post-reply-count";
    const root = mockCreateComment(postId, { content: "一级评论" });
    mockCreateComment(postId, { parentId: root.commentId, content: "回复一" });
    mockCreateComment(postId, { parentId: root.commentId, content: "回复二" });
    const third = mockCreateComment(postId, { parentId: root.commentId, content: "回复三" });

    let page = mockComments(postId, {});
    expect(page.items[0]?.replyCount).toBe(3);
    expect(page.items[0]?.replies?.map((item) => item.content)).toEqual(["回复三", "回复二"]);

    mockDeleteComment(postId, third.commentId);
    page = mockComments(postId, {});
    expect(page.items[0]?.replyCount).toBe(2);
    expect(page.items[0]?.replies?.map((item) => item.content)).toEqual(["回复二", "回复一"]);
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
});
