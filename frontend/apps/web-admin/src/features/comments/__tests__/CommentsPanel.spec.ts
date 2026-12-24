import {
  type CommentAdminSummary,
  type ListComments1Params,
  type PageResultCommentAdminSummary,
} from "@landfall/shared";
import {
  getListComments1MockHandler,
  getRestoreCommentMockHandler,
  getTakedownCommentMockHandler,
  mockError,
  useMockHandlers,
} from "@landfall/shared/mocks";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { cleanup, fireEvent, render, waitFor, within } from "@testing-library/vue";
import { http } from "msw";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { createMemoryHistory, createRouter } from "vue-router";
import CommentsPanel from "../CommentsPanel.vue";

const listCommentsMock =
  vi.fn<
    (params?: ListComments1Params, options?: unknown) => Promise<PageResultCommentAdminSummary>
  >();
const takedownCommentMock = vi.fn<(commentId: string) => Promise<void>>();
const restoreCommentMock = vi.fn<(commentId: string) => Promise<void>>();

function createComment(overrides: Partial<CommentAdminSummary> = {}): CommentAdminSummary {
  return {
    commentId: "comment-normal",
    content: "这段海岸徒步路线很实用",
    createdAt: "2026-12-08T06:00:00Z",
    nickname: "潮汐记录员",
    postId: "019ac0d6-d400-7000-8000-000000000101",
    reportCount: 0,
    status: "NORMAL",
    userId: "019ac0d6-d400-7000-8000-000000000201",
    ...overrides,
  };
}

function createPage(
  items: CommentAdminSummary[],
  overrides: Partial<PageResultCommentAdminSummary> = {},
): PageResultCommentAdminSummary {
  return {
    items,
    page: 1,
    pageSize: 10,
    total: items.length,
    hasMore: false,
    ...overrides,
  };
}

async function renderPanel(initialPath = "/comments") {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [{ path: "/comments", component: CommentsPanel }],
  });
  await router.push(initialPath);
  await router.isReady();
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  });
  const result = render(CommentsPanel, {
    global: { plugins: [[VueQueryPlugin, { queryClient }], router] },
  });
  return { ...result, router };
}

describe("CommentsPanel", () => {
  afterEach(cleanup);

  beforeEach(() => {
    listCommentsMock.mockReset();
    takedownCommentMock.mockReset();
    restoreCommentMock.mockReset();
    useMockHandlers(
      getListComments1MockHandler(({ request }) => {
        const searchParams = new URL(request.url).searchParams;
        const params: ListComments1Params = {
          page: Number(searchParams.get("page") ?? 1),
          pageSize: Number(searchParams.get("pageSize") ?? 10),
        };
        const postId = searchParams.get("postId");
        if (postId) params.postId = postId;
        if (searchParams.has("reportedOnly")) {
          params.reportedOnly = searchParams.get("reportedOnly") === "true";
        }
        return listCommentsMock(params, { signal: request.signal });
      }),
      getTakedownCommentMockHandler(({ params }) => takedownCommentMock(params.commentId)),
      getRestoreCommentMockHandler(({ params }) => restoreCommentMock(params.commentId)),
    );
  });

  it("按四种评论状态展示对应治理动作与二级回复提示", async () => {
    listCommentsMock.mockResolvedValueOnce(
      createPage([
        createComment(),
        createComment({
          commentId: "comment-shadow",
          content: "这条回复等待复审",
          status: "SHADOW_HIDDEN",
          rootId: "comment-normal",
        }),
        createComment({ commentId: "comment-takedown", status: "TAKEDOWN" }),
        createComment({ commentId: "comment-deleted", status: "DELETED" }),
      ]),
    );

    const { findByRole, findByText, getByRole, queryByRole } = await renderPanel();

    expect(await findByRole("button", { name: "下架评论 comment-normal" })).toBeTruthy();
    expect(getByRole("button", { name: "审核通过评论 comment-shadow" })).toBeTruthy();
    expect(getByRole("button", { name: "下架评论 comment-shadow" })).toBeTruthy();
    expect(getByRole("button", { name: "恢复评论 comment-takedown" })).toBeTruthy();
    expect(await findByText("用户已删")).toBeTruthy();
    expect(queryByRole("button", { name: "下架评论 comment-deleted" })).toBeNull();
    expect(queryByRole("button", { name: "恢复评论 comment-deleted" })).toBeNull();
    expect(await findByText("二级回复")).toBeTruthy();
    expect(await findByText("二级回复的公开展示同时受所属一级评论状态支配")).toBeTruthy();
  });

  it("非法作品 UUID 在客户端告警且不发列表请求", async () => {
    const { findByRole } = await renderPanel("/comments?postId=not-a-uuid");

    expect((await findByRole("alert")).textContent).toContain("请输入合法的作品 UUID");
    expect(listCommentsMock).not.toHaveBeenCalled();
  });

  it("下架失败时确认弹窗保持打开并在弹窗内展示错误", async () => {
    listCommentsMock.mockResolvedValueOnce(createPage([createComment()]));
    useMockHandlers(
      http.post("*/api/v1/admin/comments/comment-normal/takedown", () => {
        takedownCommentMock("comment-normal");
        return mockError(409, 40900, "评论状态已变化", "trace-comment-takedown");
      }),
    );

    const { findByRole, getByRole } = await renderPanel();
    await fireEvent.click(await findByRole("button", { name: "下架评论 comment-normal" }));
    const dialog = await findByRole("dialog");
    await fireEvent.click(within(dialog).getByRole("button", { name: "确认下架" }));

    const alert = await within(dialog).findByRole("alert");
    expect(alert.textContent).toContain("trace-comment-takedown");
    expect(getByRole("dialog")).toBe(dialog);
    expect(takedownCommentMock).toHaveBeenCalledWith("comment-normal");
  });

  it("筛空或删空末页后自动回退到最后有效页", async () => {
    listCommentsMock
      .mockResolvedValueOnce(createPage([], { page: 3, total: 11 }))
      .mockResolvedValueOnce(
        createPage([createComment({ content: "第 2 页有效评论" })], { page: 2, total: 11 }),
      );

    const { router, findByText } = await renderPanel("/comments?page=3");

    await waitFor(() => {
      expect(router.currentRoute.value.query.page).toBe("2");
    });
    expect(await findByText("第 2 页有效评论")).toBeTruthy();
  });

  it("展示举报次数与最近举报原因，并按 reportedOnly=true 请求列表", async () => {
    listCommentsMock.mockResolvedValue(
      createPage([
        createComment({
          commentId: "comment-reported",
          reportCount: 3,
          latestReportReason: "垃圾广告",
        }),
        createComment({ commentId: "comment-clean", reportCount: 0 }),
      ]),
    );

    const { findByRole, findByText, queryByText } = await renderPanel(
      "/comments?reportedOnly=true",
    );

    const checkbox = (await findByRole("checkbox", { name: "只看被举报" })) as HTMLInputElement;
    expect(checkbox.checked).toBe(true);
    expect(await findByText("3 次举报")).toBeTruthy();
    expect(await findByText("垃圾广告")).toBeTruthy();
    expect(queryByText("0 次举报")).toBeNull();
    expect(listCommentsMock).toHaveBeenCalledWith(
      expect.objectContaining({ reportedOnly: true, page: 1 }),
      expect.anything(),
    );
  });

  it("切换只看被举报开关会同步到 URL 并重新请求", async () => {
    listCommentsMock.mockResolvedValue(createPage([createComment()]));

    const { findByRole, router } = await renderPanel("/comments");
    await fireEvent.click(await findByRole("checkbox", { name: "只看被举报" }));

    await waitFor(() => {
      expect(router.currentRoute.value.query.reportedOnly).toBe("true");
    });
    await waitFor(() => {
      expect(listCommentsMock).toHaveBeenLastCalledWith(
        expect.objectContaining({ reportedOnly: true, page: 1 }),
        expect.anything(),
      );
    });
  });

  it("即时切换状态或举报条件会丢弃未提交草稿，外部路由变化仍同步输入框", async () => {
    listCommentsMock.mockResolvedValue(createPage([createComment()]));
    const activePostId = "019ac0d6-d400-7000-8000-000000000101";
    const nextPostId = "019ac0d6-d400-7000-8000-000000000102";
    const { findByLabelText, findByRole, router } = await renderPanel(
      `/comments?keyword=已生效&postId=${activePostId}`,
    );
    const keywordInput = (await findByLabelText("评论关键词")) as HTMLInputElement;
    const postIdInput = (await findByLabelText("作品 UUID")) as HTMLInputElement;

    await fireEvent.update(keywordInput, "未提交关键词");
    await fireEvent.update(postIdInput, nextPostId);
    expect(keywordInput.value).toBe("未提交关键词");
    expect(postIdInput.value).toBe(nextPostId);
    await fireEvent.change(await findByRole("combobox", { name: "评论状态" }), {
      target: { value: "NORMAL" },
    });

    await waitFor(() => expect(router.currentRoute.value.query.status).toBe("NORMAL"));
    expect(keywordInput.value).toBe("已生效");
    expect(postIdInput.value).toBe(activePostId);

    await fireEvent.update(keywordInput, "另一份草稿");
    await fireEvent.update(postIdInput, nextPostId);
    expect(keywordInput.value).toBe("另一份草稿");
    expect(postIdInput.value).toBe(nextPostId);
    await fireEvent.click(await findByRole("checkbox", { name: "只看被举报" }));

    await waitFor(() => expect(router.currentRoute.value.query.reportedOnly).toBe("true"));
    expect(keywordInput.value).toBe("已生效");
    expect(postIdInput.value).toBe(activePostId);

    await router.push(`/comments?keyword=外部路由&postId=${nextPostId}`);
    await waitFor(() => {
      expect(keywordInput.value).toBe("外部路由");
      expect(postIdInput.value).toBe(nextPostId);
    });
  });
});
