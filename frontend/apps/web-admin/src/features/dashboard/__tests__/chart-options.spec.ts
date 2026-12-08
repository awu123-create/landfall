import {
  AUTH_ERROR_CODES,
  ApiError,
  type ContentTypeStatResp,
  type DailyStatResp,
  type TagStatResp,
  type TopRatedPostStatResp,
} from "@landfall/shared";
import { describe, expect, it } from "vitest";
import {
  buildActivityTrendChartOption,
  buildContentTypePieOption,
  buildTopRatedPostsChartOption,
  buildTopTagsBarOption,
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

const SAMPLE_TOP_TAGS: TagStatResp[] = [
  { tagId: "01960000-0000-7000-8000-000000000001", name: "摄影", postCount: 12 },
  {
    tagId: "01960000-0000-7000-8000-000000000002",
    name: "海岛延时风光记录与随笔分享",
    postCount: 7,
  },
];

const SAMPLE_TOP_RATED: TopRatedPostStatResp[] = [
  {
    postId: "01960000-0000-7000-8000-000000000011",
    title: "星夜灯塔延时摄影记录",
    authorNickname: "观星者",
    contentType: "VIDEO",
    ratingAvg: 4.95,
    ratingCount: 18,
    likeCount: 64,
  },
  {
    postId: "01960000-0000-7000-8000-000000000012",
    title: "礁石手记",
    authorNickname: "岛主",
    contentType: "TEXT",
    ratingAvg: 4.7,
    ratingCount: 9,
    likeCount: 25,
  },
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

  it("builds content-type donut pie chart, top-tags horizontal bar, and top-rated 0..5 bar options", () => {
    const pieOption = buildContentTypePieOption(SAMPLE_CONTENT_TYPES);
    const pieSeries = Array.isArray(pieOption.series) ? pieOption.series : [];
    expect(pieSeries).toHaveLength(1);
    expect(pieSeries[0]?.type).toBe("pie");
    const pieItems = Array.isArray(pieSeries[0]?.data) ? pieSeries[0].data : [];
    expect(
      pieItems.map((entry) =>
        entry && typeof entry === "object" && "name" in entry && "value" in entry
          ? { name: entry.name, value: entry.value }
          : null,
      ),
    ).toEqual([
      { name: "纯文本", value: 6 },
      { name: "多图图文", value: 10 },
      { name: "短视频", value: 4 },
    ]);

    const tagOption = buildTopTagsBarOption(SAMPLE_TOP_TAGS);
    const tagXAxis = Array.isArray(tagOption.xAxis) ? tagOption.xAxis[0] : tagOption.xAxis;
    const tagYAxis = Array.isArray(tagOption.yAxis) ? tagOption.yAxis[0] : tagOption.yAxis;
    const tagSeries = Array.isArray(tagOption.series) ? tagOption.series : [];
    expect(tagXAxis && "minInterval" in tagXAxis ? tagXAxis.minInterval : undefined).toBe(1);
    expect(tagYAxis && "inverse" in tagYAxis ? tagYAxis.inverse : undefined).toBe(true);
    expect(tagYAxis && "data" in tagYAxis ? tagYAxis.data : []).toEqual([
      "#摄影",
      "#海岛延时风光记录与随笔分享",
    ]);
    expect(tagSeries[0]?.data).toEqual([12, 7]);

    const ratedOption = buildTopRatedPostsChartOption(SAMPLE_TOP_RATED);
    const ratedXAxis = Array.isArray(ratedOption.xAxis) ? ratedOption.xAxis[0] : ratedOption.xAxis;
    const ratedYAxis = Array.isArray(ratedOption.yAxis) ? ratedOption.yAxis[0] : ratedOption.yAxis;
    const ratedSeries = Array.isArray(ratedOption.series) ? ratedOption.series : [];
    expect(ratedXAxis && "max" in ratedXAxis ? ratedXAxis.max : undefined).toBe(5);
    expect(ratedYAxis && "inverse" in ratedYAxis ? ratedYAxis.inverse : undefined).toBe(true);
    expect(ratedYAxis && "data" in ratedYAxis ? ratedYAxis.data : []).toEqual([
      "1. 星夜灯塔延时摄影记录",
      "2. 礁石手记",
    ]);
    expect(ratedSeries[0]?.data).toEqual([4.95, 4.7]);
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
