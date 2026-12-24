import type { AiPostSummaryResp } from "@landfall/shared";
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

  it("切号后旧账号的 AI 总结慢响应不会写回", async () => {
    window.localStorage.setItem(USER_TOKEN_STORAGE_KEY, "tok-1");
    const { plugins } = createTestPlugins();
    const auth = useAuthSessionStore();
    const deferred: { resolve?: (value: AiPostSummaryResp) => void } = {};
    summarizePostMock.mockImplementation(
      () =>
        new Promise<AiPostSummaryResp>((resolve) => {
          deferred.resolve = resolve;
        }),
    );
    const { getByRole, queryByTestId } = render(AiSummaryCard, {
      props: { postId: "post-1" },
      global: { plugins },
    });

    await fireEvent.click(getByRole("button", { name: "生成 AI 总结" }));
    await waitFor(() => expect(summarizePostMock).toHaveBeenCalledWith("post-1"));

    auth.clearSession();
    deferred.resolve?.({ postSummary: "旧账号的总结", commentSummary: "旧账号的评论总结" });
    await new Promise((resolve) => setTimeout(resolve, 0));

    expect(queryByTestId("ai-summary-content")).toBeNull();
    expect(queryByTestId("ai-summary-notice")).toBeNull();
  });

  it("切号后旧请求仍在途时，新上下文不再转圈且按钮恢复可用", async () => {
    window.localStorage.setItem(USER_TOKEN_STORAGE_KEY, "tok-1");
    const { plugins } = createTestPlugins();
    const auth = useAuthSessionStore();
    const deferred: { resolve?: (value: AiPostSummaryResp) => void } = {};
    summarizePostMock.mockImplementation(
      () =>
        new Promise<AiPostSummaryResp>((resolve) => {
          deferred.resolve = resolve;
        }),
    );
    const { getByRole, queryByRole } = render(AiSummaryCard, {
      props: { postId: "post-1" },
      global: { plugins },
    });

    await fireEvent.click(getByRole("button", { name: "生成 AI 总结" }));
    await waitFor(() => expect(summarizePostMock).toHaveBeenCalledWith("post-1"));
    expect(getByRole("button", { name: "正在总结…" })).toHaveProperty("disabled", true);

    auth.setToken("tok-2");
    await waitFor(() => expect(queryByRole("button", { name: "正在总结…" })).toBeNull());
    expect(getByRole("button", { name: "生成 AI 总结" })).toHaveProperty("disabled", false);

    deferred.resolve?.({ postSummary: "旧账号的总结", commentSummary: "旧账号的评论总结" });
    await new Promise((resolve) => setTimeout(resolve, 0));
    expect(queryByRole("button", { name: "正在总结…" })).toBeNull();
  });
});
