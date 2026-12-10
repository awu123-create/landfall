import { AUTH_ERROR_CODES, ApiError, type StatOverviewResp } from "@landfall/shared";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { fireEvent, render, waitFor } from "@testing-library/vue";
import { beforeEach, describe, expect, it, vi } from "vitest";
import type { DashboardChartInstance } from "../echarts-runtime";
import StatsDashboardPanel from "../StatsDashboardPanel.vue";

const statOverviewMock = vi.fn<() => Promise<StatOverviewResp>>();
const chartSetOptionMock = vi.fn();
const chartResizeMock = vi.fn();
const chartDisposeMock = vi.fn();
const createDashboardChartMock = vi.fn<(container: HTMLElement) => DashboardChartInstance>(() => ({
  setOption: chartSetOptionMock,
  resize: chartResizeMock,
  dispose: chartDisposeMock,
}));

vi.mock("@landfall/shared", async (importOriginal) => {
  const actual = await importOriginal<typeof import("@landfall/shared")>();
  return {
    ...actual,
    statOverview: () => statOverviewMock(),
  };
});

vi.mock("../echarts-runtime", () => ({
  createDashboardChart: (container: HTMLElement) => createDashboardChartMock(container),
}));

function createOverview(overrides: Partial<StatOverviewResp> = {}): StatOverviewResp {
  return {
    totalUsers: 28,
    todayNewUsers: 3,
    todayDau: 11,
    asOfDate: "2026-12-02",
    dailyTrends: [
      { date: "2026-11-26", newUsers: 1, dau: 4 },
      { date: "2026-11-27", newUsers: 0, dau: 2 },
      { date: "2026-11-28", newUsers: 2, dau: 5 },
      { date: "2026-11-29", newUsers: 1, dau: 6 },
      { date: "2026-11-30", newUsers: 0, dau: 7 },
      { date: "2026-12-01", newUsers: 2, dau: 9 },
      { date: "2026-12-02", newUsers: 3, dau: 11 },
    ],
    totalPosts: 16,
    topTags: [
      { tagId: "01960000-0000-7000-8000-000000000001", name: "摄影", postCount: 9 },
      { tagId: "01960000-0000-7000-8000-000000000002", name: "海岛", postCount: 5 },
    ],
    contentTypeDistribution: [
      { contentType: "TEXT", count: 5 },
      { contentType: "IMAGE", count: 8 },
      { contentType: "VIDEO", count: 3 },
    ],
    topRatedPosts: [
      {
        postId: "01960000-0000-7000-8000-000000000011",
        title: "礁石星轨延时",
        authorNickname: "观星者",
        contentType: "VIDEO",
        ratingAvg: 4.92,
        ratingCount: 12,
        likeCount: 41,
      },
    ],
    ...overrides,
  };
}

function renderPanel() {
  const queryClient = new QueryClient({
    defaultOptions: {
      queries: {
        retry: false,
      },
    },
  });
  return render(StatsDashboardPanel, {
    global: {
      plugins: [[VueQueryPlugin, { queryClient }]],
    },
  });
}

describe("StatsDashboardPanel", () => {
  beforeEach(() => {
    statOverviewMock.mockReset();
    chartSetOptionMock.mockReset();
    chartResizeMock.mockReset();
    chartDisposeMock.mockReset();
    createDashboardChartMock.mockClear();
  });

  it("renders four KPI cards, initializes all four ECharts views, refreshes live counts, and disposes on unmount", async () => {
    statOverviewMock
      .mockResolvedValueOnce(createOverview())
      .mockResolvedValueOnce(
        createOverview({ totalUsers: 29, todayNewUsers: 4, todayDau: 12, totalPosts: 19 }),
      );

    const { findByText, getByRole, unmount } = renderPanel();

    expect(await findByText("28")).toBeTruthy();
    expect(await findByText("16")).toBeTruthy();
    expect(await findByText("截至 2026-12-02")).toBeTruthy();
    expect(await findByText("7 日新增 9 人")).toBeTruthy();
    expect(await findByText("峰值 DAU 11 人")).toBeTruthy();
    expect(await findByText("主力形态：多图图文")).toBeTruthy();
    expect(await findByText("礁石星轨延时")).toBeTruthy();
    expect(await findByText("4.92")).toBeTruthy();

    expect(getByRole("img", { name: "近 7 日新增注册与日活趋势图" })).toBeTruthy();
    expect(getByRole("img", { name: "内容类型占比饼图" })).toBeTruthy();
    expect(getByRole("img", { name: "热门标签分布条形图" })).toBeTruthy();
    expect(getByRole("img", { name: "高分作品评分排行图" })).toBeTruthy();
    expect(getByRole("table", { name: "近 7 日活跃统计明细" })).toBeTruthy();
    expect(getByRole("table", { name: "高分作品排行榜" })).toBeTruthy();

    await waitFor(() => {
      expect(createDashboardChartMock).toHaveBeenCalledTimes(4);
      expect(chartSetOptionMock).toHaveBeenCalledTimes(4);
    });

    await fireEvent.click(getByRole("button", { name: "刷新活跃统计数据" }));

    expect(await findByText("29")).toBeTruthy();
    expect(await findByText("19")).toBeTruthy();
    await waitFor(() => {
      expect(chartSetOptionMock).toHaveBeenCalledTimes(8);
    });

    unmount();
    expect(chartDisposeMock).toHaveBeenCalledTimes(4);
  });

  it("renders graceful empty states for content charts when no published posts or ratings exist", async () => {
    statOverviewMock.mockResolvedValueOnce(
      createOverview({
        totalPosts: 0,
        topTags: [],
        contentTypeDistribution: [
          { contentType: "TEXT", count: 0 },
          { contentType: "IMAGE", count: 0 },
          { contentType: "VIDEO", count: 0 },
        ],
        topRatedPosts: [],
      }),
    );

    const { findByText, unmount } = renderPanel();

    expect(await findByText("暂无已发布作品数据")).toBeTruthy();
    expect(await findByText("暂无关联标签的已发布作品")).toBeTruthy();
    expect(await findByText("暂无已评分的已发布作品")).toBeTruthy();

    await waitFor(() => {
      expect(createDashboardChartMock).toHaveBeenCalledTimes(1);
    });

    unmount();
    expect(chartDisposeMock).toHaveBeenCalledTimes(1);
  });

  it("renders permission error alert with traceId and allows retrying", async () => {
    statOverviewMock
      .mockRejectedValueOnce(
        new ApiError({
          code: AUTH_ERROR_CODES.ADMIN_ACCESS_DENIED,
          message: "无后台访问权限",
          httpStatus: 403,
          traceId: "trace-admin-403",
        }),
      )
      .mockResolvedValueOnce(createOverview({ totalUsers: 30 }));

    const { findByRole, findByText, getByRole } = renderPanel();

    const alert = await findByRole("alert");
    expect(alert.textContent).toContain("无权查看活跃统计");
    expect(alert.textContent).toContain("trace-admin-403");
    expect(createDashboardChartMock).not.toHaveBeenCalled();

    await fireEvent.click(getByRole("button", { name: "重新加载" }));
    expect(await findByText("30")).toBeTruthy();
  });
});
