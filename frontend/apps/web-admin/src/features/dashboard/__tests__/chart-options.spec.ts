import {
  AUTH_ERROR_CODES,
  ApiError,
  type ContentTypeStatResp,
  type DailyStatResp,
} from "@landfall/shared";
import { describe, expect, it } from "vitest";
import {
  describeOverviewError,
  formatAxisDate,
  formatContentTypeLabel,
  summarizeContentTypeDistribution,
  summarizeSevenDayWindow,
  truncateChartLabel,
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
      peakDau: 12,
    });
    expect(summarizeSevenDayWindow([])).toEqual({
      totalNewUsers: 0,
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
