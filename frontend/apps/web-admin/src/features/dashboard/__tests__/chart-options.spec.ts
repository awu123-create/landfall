import { AUTH_ERROR_CODES, ApiError, type DailyStatResp } from "@landfall/shared";
import { describe, expect, it } from "vitest";
import {
  buildActivityTrendChartOption,
  describeOverviewError,
  formatAxisDate,
  summarizeSevenDayWindow,
} from "../chart-options";
import { statKeys } from "../queries";

const SAMPLE_TRENDS: DailyStatResp[] = [
  { date: "2026-11-26", newUsers: 2, dau: 5 },
  { date: "2026-11-27", newUsers: 0, dau: 3 },
  { date: "2026-11-28", newUsers: 4, dau: 9 },
  { date: "2026-11-29", newUsers: 1, dau: 4 },
  { date: "2026-11-30", newUsers: 3, dau: 8 },
  { date: "2026-12-01", newUsers: 0, dau: 6 },
  { date: "2026-12-02", newUsers: 5, dau: 12 },
];

describe("dashboard stat helpers", () => {
  it("keeps statKeys hierarchical under admin stats prefix", () => {
    expect(statKeys.all).toEqual(["admin", "stats"]);
    expect(statKeys.overview()).toEqual(["admin", "stats", "overview"]);
    expect(statKeys.overview().slice(0, statKeys.all.length)).toEqual(statKeys.all);
  });

  it("formats ISO dates into MM/DD axis labels and summarizes seven-day totals", () => {
    expect(formatAxisDate("2026-12-02")).toBe("12/02");
    expect(formatAxisDate("custom")).toBe("custom");
    expect(summarizeSevenDayWindow(SAMPLE_TRENDS)).toEqual({
      totalNewUsers: 15,
      peakDau: 12,
    });
    expect(summarizeSevenDayWindow([])).toEqual({
      totalNewUsers: 0,
      peakDau: 0,
    });
  });

  it("builds dual-series ECharts option with integer Y-axis and aligned series data", () => {
    const option = buildActivityTrendChartOption(SAMPLE_TRENDS);
    const xAxis = Array.isArray(option.xAxis) ? option.xAxis[0] : option.xAxis;
    const yAxis = Array.isArray(option.yAxis) ? option.yAxis[0] : option.yAxis;
    const series = Array.isArray(option.series) ? option.series : [];

    expect(xAxis && "data" in xAxis ? xAxis.data : []).toEqual([
      "11/26",
      "11/27",
      "11/28",
      "11/29",
      "11/30",
      "12/01",
      "12/02",
    ]);
    expect(yAxis && "minInterval" in yAxis ? yAxis.minInterval : undefined).toBe(1);
    expect(series).toHaveLength(2);
    expect(series[0]?.type).toBe("bar");
    expect(series[0]?.data).toEqual([2, 0, 4, 1, 3, 0, 5]);
    expect(series[1]?.type).toBe("line");
    expect(series[1]?.data).toEqual([5, 3, 9, 4, 8, 6, 12]);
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
