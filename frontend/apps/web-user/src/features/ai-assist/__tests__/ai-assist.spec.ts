import {
  getPublishAssistMockHandler,
  getSummarizePostMockHandler,
  mockError,
  useMockHandlers,
} from "@landfall/shared/mocks";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { cleanup, fireEvent, render, waitFor } from "@testing-library/vue";
import { http } from "msw";
import { createPinia, setActivePinia } from "pinia";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { USER_TOKEN_STORAGE_KEY, useAuthSessionStore } from "@/stores/auth-session";
import AiPublishHelper from "../AiPublishHelper.vue";
import AiSummaryCard from "../AiSummaryCard.vue";

const { publishAssistMock, summarizePostMock } = vi.hoisted(() => ({
  publishAssistMock: vi.fn(),
  summarizePostMock: vi.fn(),
}));

function deferred<T>() {
  let resolve!: (value: T) => void;
  let reject!: (reason?: unknown) => void;
  const promise = new Promise<T>((resolvePromise, rejectPromise) => {
    resolve = resolvePromise;
    reject = rejectPromise;
  });
  return { promise, resolve, reject };
}

async function settleAsync(): Promise<void> {
  await new Promise((resolve) => setTimeout(resolve, 0));
}

function createTestPlugins() {
  const pinia = createPinia();
  setActivePinia(pinia);
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false }, mutations: { retry: false } },
  });
  return {
    pinia,
    plugins: [pinia, [VueQueryPlugin, { queryClient }] as never],
  };
}

describe("ai-assist components", () => {
  beforeEach(() => {
    window.localStorage.clear();
    publishAssistMock.mockReset();
    summarizePostMock.mockReset();
    useMockHandlers(
      getPublishAssistMockHandler(async ({ request }) => publishAssistMock(await request.json())),
      getSummarizePostMockHandler(({ params }) => summarizePostMock(params.postId)),
    );
  });

  afterEach(() => {
    cleanup();
    vi.unstubAllEnvs();
  });

  it("AiPublishHelper 未登录点击时打开登录框，不触发 AI 请求", async () => {
    const { plugins } = createTestPlugins();
    const auth = useAuthSessionStore();
    const { getByRole } = render(AiPublishHelper, {
      props: { title: "周末咖啡记录", content: "尝试手冲耶加雪菲", existingTags: [] },
      global: { plugins },
    });

    await fireEvent.click(getByRole("button", { name: "生成 AI 建议" }));

    expect(publishAssistMock).not.toHaveBeenCalled();
    expect(auth.isAuthDialogOpen).toBe(true);
    expect(auth.authNotice).toContain("登录");
  });

  it("AiPublishHelper 标题和正文均为空时仅展示提示，仅填正文也可生成候选并逐项采用", async () => {
    window.localStorage.setItem(USER_TOKEN_STORAGE_KEY, "token-user-1");
    publishAssistMock.mockResolvedValue({
      suggestedTags: ["手冲咖啡", "生活方式"],
      polishedContent: "润色后的手冲体验分享",
      summary: "一段关于手冲咖啡风味的简短笔记。",
    });

    const { plugins } = createTestPlugins();
    const onAdoptTag = vi.fn();
    const onAdoptPolish = vi.fn();
    const onAdoptSummary = vi.fn();
    const { getByRole, findByTestId, rerender } = render(AiPublishHelper, {
      props: {
        title: "   ",
        content: "   ",
        existingTags: ["生活方式"],
        "onAdopt-tag": onAdoptTag,
        "onAdopt-polish": onAdoptPolish,
        "onAdopt-summary": onAdoptSummary,
      },
      global: { plugins },
    });

    await fireEvent.click(getByRole("button", { name: "生成 AI 建议" }));
    const emptyNotice = await findByTestId("ai-publish-notice");
    expect(emptyNotice.textContent).toContain("标题或正文");
    expect(publishAssistMock).not.toHaveBeenCalled();

    await rerender({
      title: "",
      content: "尝试手冲耶加雪菲",
      existingTags: ["生活方式"],
      "onAdopt-tag": onAdoptTag,
      "onAdopt-polish": onAdoptPolish,
      "onAdopt-summary": onAdoptSummary,
    });
    await fireEvent.click(getByRole("button", { name: "生成 AI 建议" }));

    await findByTestId("ai-publish-result");
    expect(publishAssistMock).toHaveBeenCalledWith({
      title: "",
      content: "尝试手冲耶加雪菲",
      existingTags: ["生活方式"],
    });
    // 未点击采用前不自动覆盖任何字段
    expect(onAdoptTag).not.toHaveBeenCalled();
    expect(onAdoptPolish).not.toHaveBeenCalled();
    expect(onAdoptSummary).not.toHaveBeenCalled();

    await fireEvent.click(getByRole("button", { name: "+ #手冲咖啡" }));
    expect(onAdoptTag).toHaveBeenCalledWith("手冲咖啡");

    await fireEvent.click(getByRole("button", { name: "采用润色正文" }));
    expect(onAdoptPolish).toHaveBeenCalledWith("润色后的手冲体验分享");

    await fireEvent.click(getByRole("button", { name: "采用摘要到正文" }));
    expect(onAdoptSummary).toHaveBeenCalledWith("一段关于手冲咖啡风味的简短笔记。");
  });

  it("AiPublishHelper 在 429 配额耗尽与 503 服务不可用时给出内联降级提示", async () => {
    window.localStorage.setItem(USER_TOKEN_STORAGE_KEY, "token-user-1");
    let publishAssistAttempts = 0;
    useMockHandlers(
      http.post("*/api/v1/ai/publish-assist", async ({ request }) => {
        publishAssistMock(await request.json());
        publishAssistAttempts += 1;
        return publishAssistAttempts === 1
          ? mockError(429, 60001, "今日 AI 助手调用次数已达上限")
          : mockError(503, 60002, "AI 服务暂不可用，请稍后再试");
      }),
    );

    const { plugins } = createTestPlugins();
    const { getByRole, findByTestId } = render(AiPublishHelper, {
      props: { title: "标题", content: "正文", existingTags: [] },
      global: { plugins },
    });

    await fireEvent.click(getByRole("button", { name: "生成 AI 建议" }));
    const quotaNotice = await findByTestId("ai-publish-notice");
    expect(quotaNotice.textContent).toContain("今日 AI 助手调用次数已达上限");

    await fireEvent.click(getByRole("button", { name: "生成 AI 建议" }));
    await waitFor(async () => {
      const notice = await findByTestId("ai-publish-notice");
      expect(notice.textContent).toContain("AI 服务暂不可用");
    });
  });

  it("AiSummaryCard 挂载时不自动请求，点击后纯文本渲染双总结，退出登录时立即清空", async () => {
    window.localStorage.setItem(USER_TOKEN_STORAGE_KEY, "token-user-1");
    summarizePostMock.mockResolvedValue({
      postSummary: "作者分享了城市骑行路线体验。",
      commentSummary: "评论区普遍认可夜景路段的安全性。",
    });

    const { plugins } = createTestPlugins();
    const auth = useAuthSessionStore();
    const { getByRole, findByTestId, findByText, queryByTestId } = render(AiSummaryCard, {
      props: { postId: "post-1" },
      global: { plugins },
    });

    expect(summarizePostMock).not.toHaveBeenCalled();

    await fireEvent.click(getByRole("button", { name: "生成 AI 总结" }));

    await findByTestId("ai-summary-content");
    await findByText("作者分享了城市骑行路线体验。");
    await findByText("评论区普遍认可夜景路段的安全性。");

    // 退出登录或切号时立刻清空敏感展示内容
    auth.clearSession();
    await waitFor(() => {
      expect(queryByTestId("ai-summary-content")).toBeNull();
    });
  });

  it("AiSummaryCard 游客点击弹登录框，服务端 503 时展示降级提示", async () => {
    const { plugins } = createTestPlugins();
    const auth = useAuthSessionStore();
    const { getByRole, findByTestId } = render(AiSummaryCard, {
      props: { postId: "post-2" },
      global: { plugins },
    });

    await fireEvent.click(getByRole("button", { name: "生成 AI 总结" }));
    expect(summarizePostMock).not.toHaveBeenCalled();
    expect(auth.isAuthDialogOpen).toBe(true);

    auth.setToken("token-user-2");
    useMockHandlers(
      http.post<{ postId: string }>("*/api/v1/ai/posts/post-2/summary", ({ params }) => {
        summarizePostMock(params.postId);
        return mockError(503, 60002, "AI 服务暂不可用，请稍后再试");
      }),
    );
    await fireEvent.click(getByRole("button", { name: "生成 AI 总结" }));
    const alert = await findByTestId("ai-summary-notice");
    expect(alert.textContent).toContain("AI 服务暂不可用");
  });

  it("AiSummaryCard 切帖后丢弃迟到成功结果，并允许新帖独立生成", async () => {
    window.localStorage.setItem(USER_TOKEN_STORAGE_KEY, "token-user-1");
    const oldPostResponse = deferred<{ postSummary: string; commentSummary: string }>();
    summarizePostMock.mockImplementationOnce(() => oldPostResponse.promise);

    const { plugins } = createTestPlugins();
    const { getByRole, findByTestId, queryByTestId, rerender } = render(AiSummaryCard, {
      props: { postId: "post-old" },
      global: { plugins },
    });
    await fireEvent.click(getByRole("button", { name: "生成 AI 总结" }));
    await waitFor(() => expect(summarizePostMock).toHaveBeenCalledWith("post-old"));

    await rerender({ postId: "post-new" });
    expect(queryByTestId("ai-summary-content")).toBeNull();
    expect(getByRole("button", { name: "生成 AI 总结" })).toBeTruthy();

    oldPostResponse.resolve({
      postSummary: "旧帖正文总结",
      commentSummary: "旧帖评论总结",
    });
    await settleAsync();
    expect(queryByTestId("ai-summary-content")).toBeNull();
    expect(queryByTestId("ai-summary-notice")).toBeNull();

    summarizePostMock.mockResolvedValueOnce({
      postSummary: "新帖正文总结",
      commentSummary: "新帖评论总结",
    });
    await fireEvent.click(getByRole("button", { name: "生成 AI 总结" }));
    expect((await findByTestId("ai-summary-content")).textContent).toContain("新帖正文总结");
    expect(summarizePostMock).toHaveBeenLastCalledWith("post-new");
  });

  it("AiPublishHelper 切号后丢弃迟到结果与错误，不污染新账号界面", async () => {
    window.localStorage.setItem(USER_TOKEN_STORAGE_KEY, "token-user-1");
    const oldAccountResponse = deferred<{
      suggestedTags: string[];
      polishedContent: string;
      summary: string;
    }>();
    publishAssistMock.mockImplementationOnce(() => oldAccountResponse.promise);

    const { plugins } = createTestPlugins();
    const auth = useAuthSessionStore();
    const { getByRole, queryByTestId } = render(AiPublishHelper, {
      props: { title: "标题", content: "正文", existingTags: [] },
      global: { plugins },
    });
    await fireEvent.click(getByRole("button", { name: "生成 AI 建议" }));
    await waitFor(() => expect(publishAssistMock).toHaveBeenCalledTimes(1));

    auth.setToken("token-user-2");
    oldAccountResponse.resolve({
      suggestedTags: ["旧账号标签"],
      polishedContent: "旧账号润色",
      summary: "旧账号摘要",
    });
    await settleAsync();
    expect(queryByTestId("ai-publish-result")).toBeNull();
    expect(queryByTestId("ai-publish-notice")).toBeNull();

    const oldAccountError = deferred<never>();
    publishAssistMock.mockImplementationOnce(() => oldAccountError.promise);
    await fireEvent.click(getByRole("button", { name: "生成 AI 建议" }));
    await waitFor(() => expect(publishAssistMock).toHaveBeenCalledTimes(2));
    auth.setToken("token-user-3");
    oldAccountError.reject(new Error("旧账号请求失败"));
    await settleAsync();
    expect(queryByTestId("ai-publish-result")).toBeNull();
    expect(queryByTestId("ai-publish-notice")).toBeNull();
  });

  it("VITE_USE_MOCK_FEED=true 时两个 AI 操作使用本地演示数据且不打网络", async () => {
    vi.stubEnv("VITE_USE_MOCK_FEED", "true");
    window.localStorage.setItem(USER_TOKEN_STORAGE_KEY, "token-user-1");
    const { plugins } = createTestPlugins();
    const summary = render(AiSummaryCard, {
      props: { postId: "post-demo" },
      global: { plugins },
    });
    const helper = render(AiPublishHelper, {
      props: { title: "演示标题", content: "演示正文", existingTags: [] },
      global: { plugins },
    });

    await fireEvent.click(summary.getByRole("button", { name: "生成 AI 总结" }));
    await fireEvent.click(helper.getByRole("button", { name: "生成 AI 建议" }));

    expect(await summary.findByTestId("ai-summary-content")).toBeTruthy();
    expect(await helper.findByTestId("ai-publish-result")).toBeTruthy();
    expect(summarizePostMock).not.toHaveBeenCalled();
    expect(publishAssistMock).not.toHaveBeenCalled();
  });
});
