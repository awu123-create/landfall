import type { StatOverviewResp } from "@landfall/shared";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { cleanup, render, within } from "@testing-library/vue";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import StatsDashboardPanel from "../StatsDashboardPanel.vue";

const { statOverviewMock } = vi.hoisted(() => ({
  statOverviewMock: vi.fn<() => Promise<StatOverviewResp>>(),
}));

vi.mock("@landfall/shared", async (importOriginal) => {
  const actual = await importOriginal<typeof import("@landfall/shared")>();
  return {
    ...actual,
    statOverview: () => statOverviewMock(),
  };
});

// 图表画布在 happy-dom 中无意义，用空实现替换，面板断言只关注可访问的表格与文案。
vi.mock("../echarts-runtime", () => ({
  createDashboardChart: () => ({
    setOption() {},
    resize() {},
    dispose() {},
  }),
}));

function createOverview(overrides: Partial<StatOverviewResp> = {}): StatOverviewResp {
  return {
    totalUsers: 28,
    todayNewUsers: 3,
    todayDau: 11,
    asOfDate: "2026-12-02",
    dailyTrends: [
      { date: "2026-11-26", newUsers: 1, dau: 4, postCount: 0 },
      { date: "2026-11-27", newUsers: 0, dau: 2, postCount: 2 },
      { date: "2026-11-28", newUsers: 2, dau: 5, postCount: 0 },
      { date: "2026-11-29", newUsers: 1, dau: 6, postCount: 0 },
      { date: "2026-11-30", newUsers: 0, dau: 3, postCount: 1234 },
      { date: "2026-12-01", newUsers: 4, dau: 9, postCount: 0 },
      { date: "2026-12-02", newUsers: 3, dau: 11, postCount: 5 },
    ],
    totalPosts: 18,
    topTags: [],
    contentTypeDistribution: [
      { contentType: "TEXT", count: 6 },
      { contentType: "IMAGE", count: 8 },
      { contentType: "VIDEO", count: 4 },
    ],
    topRatedPosts: [],
    activeUsers: [
      { userId: "01960000-0000-7000-8000-000000000001", nickname: "观星者", actionCount: 1024 },
      { userId: "01960000-0000-7000-8000-000000000002", nickname: "礁石岛主", actionCount: 37 },
    ],
    ...overrides,
  };
}

function renderPanel() {
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(StatsDashboardPanel, {
    global: { plugins: [[VueQueryPlugin, { queryClient }]] },
  });
}

describe("StatsDashboardPanel", () => {
  beforeEach(() => {
    statOverviewMock.mockReset();
  });

  afterEach(cleanup);

  it("展示近 7 日新增作品列、汇总徽标与活跃用户 Top 8 排行表", async () => {
    statOverviewMock.mockResolvedValue(createOverview());

    const { findByRole, getByText } = renderPanel();

    const trendTable = within(await findByRole("table", { name: "近 7 日活跃统计明细" }));
    expect(trendTable.getByRole("columnheader", { name: "新增作品" })).toBeTruthy();
    expect(trendTable.getByText("1,234")).toBeTruthy();
    expect(getByText("7 日新增作品 1,241 篇")).toBeTruthy();

    const rankTable = within(await findByRole("table", { name: "近 7 日活跃用户排行榜" }));
    expect(rankTable.getByText("#1")).toBeTruthy();
    expect(rankTable.getByText("观星者")).toBeTruthy();
    expect(rankTable.getByText("1,024")).toBeTruthy();
    expect(rankTable.getByText("#2")).toBeTruthy();
    expect(rankTable.getByText("礁石岛主")).toBeTruthy();
    expect(getByText("Top 2")).toBeTruthy();
  });

  it("近 7 日无活跃用户时展示空数据态而不渲染排行表", async () => {
    statOverviewMock.mockResolvedValue(createOverview({ activeUsers: [] }));

    const { findByText, queryByRole } = renderPanel();

    expect(await findByText("暂无近 7 日活跃用户数据")).toBeTruthy();
    expect(queryByRole("table", { name: "近 7 日活跃用户排行榜" })).toBeNull();
  });
});
