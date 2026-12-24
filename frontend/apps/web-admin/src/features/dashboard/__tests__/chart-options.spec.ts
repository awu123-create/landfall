import {
  AUTH_ERROR_CODES,
  ApiError,
  type ActiveUserStatResp,
  type ContentTypeStatResp,
  type DailyStatResp,
} from "@landfall/shared";
import { describe, expect, it } from "vitest";
import {
  buildActiveUsersChartOption,
  buildActivityTrendChartOption,
  type DashboardChartOption,
  describeOverviewError,
  formatAxisDate,
  formatContentTypeLabel,
  summarizeContentTypeDistribution,
  summarizeSevenDayWindow,
  truncateChartLabel,
} from "../chart-options";
import { statKeys } from "../queries";

const SAMPLE_TRENDS: DailyStatResp[] = [
  { date: "2026-11-26", newUsers: 2, dau: 5, postCount: 1 },
  { date: "2026-11-27", newUsers: 0, dau: 3, postCount: 0 },
  { date: "2026-11-28", newUsers: 4, dau: 9, postCount: 6 },
  { date: "2026-11-29", newUsers: 1, dau: 4, postCount: 2 },
  { date: "2026-11-30", newUsers: 3, dau: 8, postCount: 0 },
  { date: "2026-12-01", newUsers: 0, dau: 6, postCount: 3 },
  { date: "2026-12-02", newUsers: 5, dau: 12, postCount: 4 },
];

const SAMPLE_ACTIVE_USERS: ActiveUserStatResp[] = [
  { userId: "01960000-0000-7000-8000-000000000001", nickname: "观星者", actionCount: 1024 },
  {
    userId: "01960000-0000-7000-8000-000000000002",
    nickname: "<b>海岛延时风光记录与随笔分享达人</b>",
    actionCount: 7,
  },
];

function renderTooltip(option: DashboardChartOption, params: unknown): string {
  const tooltip = Array.isArray(option.tooltip) ? option.tooltip[0] : option.tooltip;
  const formatter = tooltip && "formatter" in tooltip ? tooltip.formatter : undefined;
  if (typeof formatter !== "function") {
    throw new Error("tooltip formatter is not a function");
  }
  return String((formatter as (input: unknown) => unknown)(params));
}

const SAMPLE_CONTENT_TYPES: ContentTypeStatResp[] = [
  { contentType: "TEXT", count: 6 },
  { contentType: "IMAGE", count: 10 },
  { contentType: "VIDEO", count: 4 },
];

describe("dashboard stat helpers", () => {
  it("keeps statKeys hierarchical under admin stats prefix", () => {
    expect(statKeys.all).toEqual(["admin", "stats"]);
    expect(statKeys.overview()).toEqual(["admin", "stats", "overview"]);
    expect(statKeys.overview().slice(0, statKeys.all.length)).toEqual(statKeys.all);
  });

  it("formats labels, truncates long text, and summarizes seven-day & content-type windows", () => {
    expect(formatAxisDate("2026-12-02")).toBe("12/02");
    expect(formatAxisDate("custom")).toBe("custom");
    expect(formatContentTypeLabel("TEXT")).toBe("纯文本");
    expect(formatContentTypeLabel("IMAGE")).toBe("多图图文");
    expect(formatContentTypeLabel("VIDEO")).toBe("短视频");
    expect(formatContentTypeLabel("OTHER")).toBe("OTHER");
    expect(truncateChartLabel("短标题", 6)).toBe("短标题");
    expect(truncateChartLabel("超过长度限制的作品标题", 6)).toBe("超过长度限…");

    expect(summarizeSevenDayWindow(SAMPLE_TRENDS)).toEqual({
      totalNewUsers: 15,
      totalNewPosts: 16,
      peakDau: 12,
    });
    expect(summarizeSevenDayWindow([])).toEqual({
      totalNewUsers: 0,
      totalNewPosts: 0,
      peakDau: 0,
    });

    expect(summarizeContentTypeDistribution(SAMPLE_CONTENT_TYPES)).toEqual({
      total: 20,
      dominantLabel: "多图图文",
    });
    expect(
      summarizeContentTypeDistribution([
        { contentType: "TEXT", count: 0 },
        { contentType: "IMAGE", count: 0 },
        { contentType: "VIDEO", count: 0 },
      ]),
    ).toEqual({
      total: 0,
      dominantLabel: null,
    });
  });

  it("builds trend option with registration bar, new-post line and DAU line aligned on seven days", () => {
    const option = buildActivityTrendChartOption(SAMPLE_TRENDS);
    const yAxis = Array.isArray(option.yAxis) ? option.yAxis[0] : option.yAxis;
    const series = Array.isArray(option.series) ? option.series : [];

    expect(yAxis && "minInterval" in yAxis ? yAxis.minInterval : undefined).toBe(1);
    expect(series.map((item) => item.name)).toEqual(["新增注册", "新增有效公开作品", "日活 (DAU)"]);
    expect(series.map((item) => item.type)).toEqual(["bar", "line", "line"]);
    expect(series[0]?.data).toEqual([2, 0, 4, 1, 3, 0, 5]);
    expect(series[1]?.data).toEqual([1, 0, 6, 2, 0, 3, 4]);
    expect(series[2]?.data).toEqual([5, 3, 9, 4, 8, 6, 12]);

    // 新增有效公开作品以“篇”计量，新增注册与 DAU 以“人”计量
    const tooltip = renderTooltip(option, [
      { dataIndex: 2, name: "11/28", seriesName: "新增注册", marker: "", value: 4 },
      { dataIndex: 2, name: "11/28", seriesName: "新增有效公开作品", marker: "", value: 6 },
      { dataIndex: 2, name: "11/28", seriesName: "日活 (DAU)", marker: "", value: 9 },
    ]);
    expect(tooltip).toContain("2026-11-28");
    expect(tooltip).toContain("新增注册：<strong>4</strong> 人");
    expect(tooltip).toContain("新增有效公开作品：<strong>6</strong> 篇");
    expect(tooltip).toContain("日活 (DAU)：<strong>9</strong> 人");
  });

  it("builds active-users horizontal bar option with truncated labels and escaped tooltip", () => {
    const option = buildActiveUsersChartOption(SAMPLE_ACTIVE_USERS);
    const xAxis = Array.isArray(option.xAxis) ? option.xAxis[0] : option.xAxis;
    const yAxis = Array.isArray(option.yAxis) ? option.yAxis[0] : option.yAxis;
    const series = Array.isArray(option.series) ? option.series : [];

    expect(xAxis && "minInterval" in xAxis ? xAxis.minInterval : undefined).toBe(1);
    expect(yAxis && "inverse" in yAxis ? yAxis.inverse : undefined).toBe(true);
    expect(yAxis && "data" in yAxis ? yAxis.data : []).toEqual([
      "1. 观星者",
      "2. <b>海岛延时风光记录与随…",
    ]);
    expect(series).toHaveLength(1);
    expect(series[0]?.type).toBe("bar");
    expect(series[0]?.data).toEqual([1024, 7]);

    const tooltip = renderTooltip(option, [{ dataIndex: 1, name: "x", marker: "", value: 7 }]);
    expect(tooltip).toContain("&lt;b&gt;海岛延时风光记录与随笔分享达人&lt;/b&gt;");
    expect(tooltip).not.toContain("<b>");
    expect(tooltip).toContain("<strong>7</strong> 次");
  });

  it("classifies auth, permission, business, and transport errors by numeric ErrorCode", () => {
    const unauthenticated = describeOverviewError(
      new ApiError({
        code: AUTH_ERROR_CODES.SESSION_EXPIRED,
        message: "登录会话已失效",
        httpStatus: 401,
        traceId: "trace-401",
      }),
    );
    expect(unauthenticated.kind).toBe("unauthenticated");
    expect(unauthenticated.traceId).toBe("trace-401");

    const forbidden = describeOverviewError(
      new ApiError({
        code: AUTH_ERROR_CODES.ADMIN_ACCESS_DENIED,
        message: "无后台访问权限",
        httpStatus: 403,
        traceId: "trace-403",
      }),
    );
    expect(forbidden.kind).toBe("forbidden");
    expect(forbidden.traceId).toBe("trace-403");

    const serverError = describeOverviewError(
      new ApiError({
        code: 10500,
        message: "服务器内部错误",
        httpStatus: 500,
        traceId: "trace-500",
      }),
    );
    expect(serverError).toEqual({
      kind: "failed",
      title: "统计数据加载失败",
      detail: "服务器内部错误",
      traceId: "trace-500",
    });

    const unknown = describeOverviewError(new Error("boom"));
    expect(unknown.kind).toBe("failed");
    expect(unknown.traceId).toBeUndefined();
  });
});
