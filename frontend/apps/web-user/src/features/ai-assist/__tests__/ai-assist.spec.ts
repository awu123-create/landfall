import { ApiError } from "@landfall/shared";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { cleanup, fireEvent, render, waitFor } from "@testing-library/vue";
import { createPinia, setActivePinia } from "pinia";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { USER_TOKEN_STORAGE_KEY, useAuthSessionStore } from "@/stores/auth-session";
import AiPublishHelper from "../AiPublishHelper.vue";
import AiSummaryCard from "../AiSummaryCard.vue";

const { getAiQuotaMock, publishAssistMock, summarizePostMock } = vi.hoisted(() => ({
  getAiQuotaMock: vi.fn(),
  publishAssistMock: vi.fn(),
  summarizePostMock: vi.fn(),
}));

vi.mock("@landfall/shared", async (importOriginal) => {
  const actual = await importOriginal<typeof import("@landfall/shared")>();
  return {
    ...actual,
    getAiQuota: getAiQuotaMock,
    publishAssist: publishAssistMock,
    summarizePost: summarizePostMock,
  };
});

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
    getAiQuotaMock.mockReset();
    publishAssistMock.mockReset();
    summarizePostMock.mockReset();
    getAiQuotaMock.mockResolvedValue({ dailyLimit: 20, remaining: 18, resetDate: "2026-12-14" });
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

    expect(getAiQuotaMock).not.toHaveBeenCalled();

    await fireEvent.click(getByRole("button", { name: "一键辅助" }));

    expect(publishAssistMock).not.toHaveBeenCalled();
    expect(auth.isAuthDialogOpen).toBe(true);
    expect(auth.authNotice).toContain("登录");
  });

  it("AiPublishHelper 登录后展示建议并支持采纳标签、润色和追加摘要", async () => {
    window.localStorage.setItem(USER_TOKEN_STORAGE_KEY, "token-user-1");
    publishAssistMock.mockResolvedValue({
      suggestedTags: ["手冲咖啡", "生活方式"],
      polishedTitle: "周末手冲咖啡笔记",
      polishedContent: "润色后的手冲体验分享",
      summary: "一段关于手冲咖啡风味的简短笔记。",
      model: "gpt-4o-mini",
      remainingDailyQuota: 17,
    });

    const { plugins } = createTestPlugins();
    const onAdoptTag = vi.fn();
    const onApplyPolish = vi.fn();
    const onAppendSummary = vi.fn();
    const { getByRole, findByTestId, findByText } = render(AiPublishHelper, {
      props: {
        title: "周末咖啡记录",
        content: "尝试手冲耶加雪菲",
        existingTags: ["生活方式"],
        "onAdopt-tag": onAdoptTag,
        "onApply-polish": onApplyPolish,
        "onAppend-summary": onAppendSummary,
      },
      global: { plugins },
    });

    await fireEvent.click(getByRole("button", { name: "一键辅助" }));

    await findByTestId("ai-publish-result");
    await findByText("今日剩余 17 / 20 次");

    expect(publishAssistMock).toHaveBeenCalledWith({
      title: "周末咖啡记录",
      content: "尝试手冲耶加雪菲",
      existingTags: ["生活方式"],
      mode: "ALL",
    });

    await fireEvent.click(getByRole("button", { name: "+ #手冲咖啡" }));
    expect(onAdoptTag).toHaveBeenCalledWith("手冲咖啡");

    await fireEvent.click(getByRole("button", { name: "应用润色到标题与正文" }));
    expect(onApplyPolish).toHaveBeenCalledWith({
      title: "周末手冲咖啡笔记",
      content: "润色后的手冲体验分享",
    });

    await fireEvent.click(getByRole("button", { name: "追加摘要到正文" }));
    expect(onAppendSummary).toHaveBeenCalledWith("一段关于手冲咖啡风味的简短笔记。");
  });

  it("AiPublishHelper 在 429 配额耗尽与 503 服务不可用时给出优雅降级提示", async () => {
    window.localStorage.setItem(USER_TOKEN_STORAGE_KEY, "token-user-1");
    publishAssistMock
      .mockRejectedValueOnce(
        new ApiError({ code: 60001, httpStatus: 429, message: "今日 AI 配额已用尽" }),
      )
      .mockRejectedValueOnce(
        new ApiError({ code: 60002, httpStatus: 503, message: "AI 模型暂不可用" }),
      );

    const { plugins } = createTestPlugins();
    const { getByRole, findByTestId } = render(AiPublishHelper, {
      props: { title: "标题", content: "正文", existingTags: [] },
      global: { plugins },
    });

    await fireEvent.click(getByRole("button", { name: "推荐标签" }));
    const quotaNotice = await findByTestId("ai-publish-notice");
    expect(quotaNotice.textContent).toContain("今日 AI 配额已用尽");

    await fireEvent.click(getByRole("button", { name: "润色文案" }));
    await waitFor(async () => {
      const notice = await findByTestId("ai-publish-notice");
      expect(notice.textContent).toContain("AI 模型暂不可用");
    });
  });

  it("AiSummaryCard 挂载时不自动请求，点击后渲染双总结结果", async () => {
    window.localStorage.setItem(USER_TOKEN_STORAGE_KEY, "token-user-1");
    summarizePostMock.mockResolvedValue({
      postId: "post-1",
      contentSummary: "作者分享了城市骑行路线体验。",
      commentSummary: "评论区普遍认可夜景路段的安全性。",
      highlights: ["推荐傍晚出发", "补给点充足"],
      analyzedCommentCount: 5,
      model: "gpt-4o-mini",
      remainingDailyQuota: 16,
      generatedAt: "2026-12-14T10:00:00Z",
    });

    const { plugins } = createTestPlugins();
    const { getByRole, findByTestId, findByText } = render(AiSummaryCard, {
      props: { postId: "post-1" },
      global: { plugins },
    });

    expect(summarizePostMock).not.toHaveBeenCalled();

    await fireEvent.click(getByRole("button", { name: "生成 AI 总结" }));

    await findByTestId("ai-summary-content");
    await findByText("作者分享了城市骑行路线体验。");
    await findByText("评论区普遍认可夜景路段的安全性。");
    await findByText("评论观点（已分析 5 条公开评论）");
    await findByText("推荐傍晚出发");
    await findByText("今日剩余 16 次");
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
    summarizePostMock.mockRejectedValueOnce(
      new ApiError({ code: 60002, httpStatus: 503, message: "AI 服务当前未开启" }),
    );
    await fireEvent.click(getByRole("button", { name: "生成 AI 总结" }));
    const alert = await findByTestId("ai-summary-notice");
    expect(alert.textContent).toContain("AI 服务当前未开启");
  });
});
