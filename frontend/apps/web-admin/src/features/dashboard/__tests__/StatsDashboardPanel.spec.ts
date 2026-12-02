import { AUTH_ERROR_CODES, ApiError, type StatOverviewResp } from "@landfall/shared";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { fireEvent, render, waitFor } from "@testing-library/vue";
import { beforeEach, describe, expect, it, vi } from "vitest";
import type { TrendChartInstance } from "../echarts-runtime";
import StatsDashboardPanel from "../StatsDashboardPanel.vue";

const statOverviewMock = vi.fn<() => Promise<StatOverviewResp>>();
const chartSetOptionMock = vi.fn();
const chartResizeMock = vi.fn();
const chartDisposeMock = vi.fn();
const createTrendChartMock = vi.fn<(container: HTMLElement) => TrendChartInstance>(() => ({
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
  createTrendChart: (container: HTMLElement) => createTrendChartMock(container),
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
    createTrendChartMock.mockClear();
  });

  it("renders KPI cards, initializes ECharts trend chart, refreshes live counts, and disposes on unmount", async () => {
    statOverviewMock
      .mockResolvedValueOnce(createOverview())
      .mockResolvedValueOnce(createOverview({ totalUsers: 29, todayNewUsers: 4, todayDau: 12 }));

    const { findByText, getByRole, unmount } = renderPanel();

    expect(await findByText("28")).toBeTruthy();
    expect(await findByText("截至 2026-12-02")).toBeTruthy();
    expect(await findByText("7 日新增 9 人")).toBeTruthy();
    expect(await findByText("峰值 DAU 11 人")).toBeTruthy();
    expect(getByRole("img", { name: "近 7 日新增注册与日活趋势图" })).toBeTruthy();
    expect(getByRole("table", { name: "近 7 日活跃统计明细" })).toBeTruthy();

    await waitFor(() => {
      expect(createTrendChartMock).toHaveBeenCalledTimes(1);
      expect(chartSetOptionMock).toHaveBeenCalledTimes(1);
    });

    await fireEvent.click(getByRole("button", { name: "刷新活跃统计数据" }));

    expect(await findByText("29")).toBeTruthy();
    await waitFor(() => {
      expect(chartSetOptionMock).toHaveBeenCalledTimes(2);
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
    expect(createTrendChartMock).not.toHaveBeenCalled();

    await fireEvent.click(getByRole("button", { name: "重新加载" }));
    expect(await findByText("30")).toBeTruthy();
  });
});
