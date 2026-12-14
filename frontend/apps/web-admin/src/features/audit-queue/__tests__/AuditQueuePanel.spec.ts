import { ApiError } from "@landfall/shared";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { cleanup, fireEvent, render, waitFor } from "@testing-library/vue";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { createMemoryHistory, createRouter } from "vue-router";
import AuditQueuePanel from "../AuditQueuePanel.vue";

const { listAuditQueueMock, listAuditRecordsMock, approveAuditItemMock, rejectAuditItemMock } =
  vi.hoisted(() => ({
    listAuditQueueMock: vi.fn(),
    listAuditRecordsMock: vi.fn(),
    approveAuditItemMock: vi.fn(),
    rejectAuditItemMock: vi.fn(),
  }));

vi.mock("@landfall/shared", async (importOriginal) => {
  const actual = await importOriginal<typeof import("@landfall/shared")>();
  return {
    ...actual,
    listAuditQueue: listAuditQueueMock,
    listAuditRecords: listAuditRecordsMock,
    approveAuditItem: approveAuditItemMock,
    rejectAuditItem: rejectAuditItemMock,
  };
});

async function renderPanel(initialPath = "/audit") {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false }, mutations: { retry: false } },
  });
  const invalidateSpy = vi.spyOn(queryClient, "invalidateQueries");
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [{ path: "/audit", name: "admin-audit-queue", component: AuditQueuePanel }],
  });
  await router.push(initialPath);
  await router.isReady();
  const rendered = render(AuditQueuePanel, {
    global: { plugins: [router, [VueQueryPlugin, { queryClient }] as never] },
  });
  return { ...rendered, queryClient, invalidateSpy, router };
}

describe("AuditQueuePanel", () => {
  beforeEach(() => {
    listAuditQueueMock.mockReset();
    listAuditRecordsMock.mockReset();
    approveAuditItemMock.mockReset();
    rejectAuditItemMock.mockReset();

    listAuditQueueMock.mockResolvedValue({
      items: [
        {
          targetType: "POST",
          targetId: "11111111-1111-1111-1111-111111111111",
          postId: "11111111-1111-1111-1111-111111111111",
          postType: "TEXT",
          authorId: "u-1",
          authorNickname: "作者甲",
          title: "可疑测评分享",
          content: "正文包含待复核联系方式",
          visibility: "PUBLIC",
          contentStatus: "PUBLISHED",
          auditStatus: "MANUAL_REVIEW",
          latestSource: "AI",
          latestReason: "AI 建议人工核实导流文本",
          createdAt: "2026-12-14T08:00:00Z",
          latestAuditAt: "2026-12-14T08:01:00Z",
        },
        {
          targetType: "COMMENT",
          targetId: "22222222-2222-2222-2222-222222222222",
          postId: "11111111-1111-1111-1111-111111111111",
          authorId: "u-2",
          authorNickname: "评论乙",
          content: "影子隐藏评论正文",
          contentStatus: "SHADOW_HIDDEN",
          auditStatus: "MANUAL_REVIEW",
          latestSource: "DFA",
          latestReason: "命中灰色敏感词，进入影子隐藏等待人工复审",
          createdAt: "2026-12-14T08:02:00Z",
          latestAuditAt: "2026-12-14T08:02:00Z",
        },
      ],
      page: 1,
      pageSize: 10,
      total: 2,
      hasMore: false,
    });
    listAuditRecordsMock.mockResolvedValue({
      items: [
        {
          recordId: "rec-1",
          targetType: "POST",
          targetId: "11111111-1111-1111-1111-111111111111",
          decisionSource: "AI",
          action: "FLAG",
          fromAuditStatus: "PENDING_AI",
          toAuditStatus: "MANUAL_REVIEW",
          fromContentStatus: "PUBLISHED",
          toContentStatus: "PUBLISHED",
          reason: "AI 建议人工核实导流文本",
          modelName: "gpt-4o-mini",
          createdAt: "2026-12-14T08:01:00Z",
        },
      ],
      page: 1,
      pageSize: 10,
      total: 1,
      hasMore: false,
    });
    approveAuditItemMock.mockResolvedValue(undefined);
    rejectAuditItemMock.mockResolvedValue(undefined);
  });

  afterEach(() => {
    cleanup();
  });

  it("默认加载待人工复审队列并展示作品与影子隐藏评论", async () => {
    const { findByText } = await renderPanel();

    await findByText("可疑测评分享");
    await findByText("影子隐藏评论正文");
    expect(listAuditQueueMock).toHaveBeenCalledWith(
      expect.objectContaining({ auditStatus: "MANUAL_REVIEW", page: 1, pageSize: 10 }),
      expect.any(Object),
    );
  });

  it("点击驳回并在弹窗输入理由后调用 rejectAuditItem 且刷新关联缓存", async () => {
    const { getByRole, getByLabelText, findByText, invalidateSpy } = await renderPanel();
    await findByText("可疑测评分享");

    await fireEvent.click(
      getByRole("button", { name: "驳回 POST 11111111-1111-1111-1111-111111111111" }),
    );
    await fireEvent.update(getByLabelText("审核意见（可选）"), "确认违规导流");
    await fireEvent.click(getByRole("button", { name: "确认驳回" }));

    await waitFor(() =>
      expect(rejectAuditItemMock).toHaveBeenCalledWith(
        "POST",
        "11111111-1111-1111-1111-111111111111",
        { reason: "确认违规导流" },
      ),
    );
    await waitFor(() => {
      expect(invalidateSpy).toHaveBeenCalledWith({ queryKey: ["admin", "audit"] });
      expect(invalidateSpy).toHaveBeenCalledWith({ queryKey: ["admin", "posts"] });
      expect(invalidateSpy).toHaveBeenCalledWith({ queryKey: ["admin", "comments"] });
      expect(invalidateSpy).toHaveBeenCalledWith({ queryKey: ["admin", "stats"] });
    });
  });

  it("复审通过失败时弹窗内联展示错误且不静默关闭", async () => {
    approveAuditItemMock.mockRejectedValueOnce(
      new ApiError({ code: 20003, httpStatus: 403, message: "缺少复审权限" }),
    );
    const { getByRole, findByText, findByRole } = await renderPanel();
    await findByText("影子隐藏评论正文");

    await fireEvent.click(
      getByRole("button", { name: "通过 COMMENT 22222222-2222-2222-2222-222222222222" }),
    );
    await fireEvent.click(getByRole("button", { name: "确认通过" }));

    const alert = await findByRole("alert");
    expect(alert.textContent).toContain("没有该操作的后台权限");
    expect(getByRole("button", { name: "确认通过" })).toBeTruthy();
  });

  it("点击条目的留痕按钮切换到审核留痕页并按对象筛选", async () => {
    const { getByRole, findByText } = await renderPanel();
    await findByText("可疑测评分享");

    await fireEvent.click(
      getByRole("button", { name: "留痕 POST 11111111-1111-1111-1111-111111111111" }),
    );

    await findByText("PENDING_AI → MANUAL_REVIEW");
    expect(listAuditRecordsMock).toHaveBeenCalledWith(
      expect.objectContaining({
        targetType: "POST",
        targetId: "11111111-1111-1111-1111-111111111111",
      }),
      expect.any(Object),
    );
  });
});
