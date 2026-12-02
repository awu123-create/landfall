import { AUTH_ERROR_CODES, isApiError, type DailyStatResp } from "@landfall/shared";
import type { BarSeriesOption, LineSeriesOption } from "echarts/charts";
import type {
  GridComponentOption,
  LegendComponentOption,
  TooltipComponentOption,
} from "echarts/components";
import type { ComposeOption } from "echarts/core";

export type ActivityTrendChartOption = ComposeOption<
  | BarSeriesOption
  | LineSeriesOption
  | GridComponentOption
  | TooltipComponentOption
  | LegendComponentOption
>;

export interface SevenDaySummary {
  totalNewUsers: number;
  peakDau: number;
}

export interface OverviewErrorState {
  kind: "unauthenticated" | "forbidden" | "failed";
  title: string;
  detail: string;
  traceId?: string;
}

const SERIES_LABELS = {
  newUsers: "新增注册",
  dau: "日活 (DAU)",
} as const;

const CHART_PALETTE = {
  newUsersBar: "#3b82f6",
  dauLine: "#0f766e",
  dauAreaTop: "rgba(15, 118, 110, 0.22)",
  dauAreaBottom: "rgba(15, 118, 110, 0.02)",
  axisLabel: "#64748b",
  axisLine: "#cbd5e1",
  splitLine: "#e2e8f0",
} as const;

const ISO_DATE_RE = /^\d{4}-(\d{2})-(\d{2})$/;

export function formatAxisDate(isoDate: string): string {
  const match = ISO_DATE_RE.exec(isoDate);
  if (!match) {
    return isoDate;
  }
  return `${match[1]}/${match[2]}`;
}

export function summarizeSevenDayWindow(trends: readonly DailyStatResp[]): SevenDaySummary {
  let totalNewUsers = 0;
  let peakDau = 0;
  for (const item of trends) {
    totalNewUsers += item.newUsers;
    if (item.dau > peakDau) {
      peakDau = item.dau;
    }
  }
  return { totalNewUsers, peakDau };
}

export function buildActivityTrendChartOption(
  trends: readonly DailyStatResp[],
): ActivityTrendChartOption {
  const fullDates = trends.map((item) => item.date);
  const axisLabels = fullDates.map(formatAxisDate);
  const newUsersSeries = trends.map((item) => item.newUsers);
  const dauSeries = trends.map((item) => item.dau);

  return {
    color: [CHART_PALETTE.newUsersBar, CHART_PALETTE.dauLine],
    tooltip: {
      trigger: "axis",
      axisPointer: {
        type: "shadow",
      },
      formatter: (rawParams) => {
        const items = Array.isArray(rawParams) ? rawParams : [rawParams];
        const first = items[0];
        if (!first) {
          return "";
        }
        const index = typeof first.dataIndex === "number" ? first.dataIndex : -1;
        const header = fullDates[index] ?? first.name ?? "";
        const lines = items.map((entry) => {
          const marker = typeof entry.marker === "string" ? entry.marker : "";
          const label = entry.seriesName ?? "";
          const count = typeof entry.value === "number" ? entry.value.toLocaleString("zh-CN") : "0";
          return `${marker}${label}：<strong>${count}</strong> 人`;
        });
        return `<div style="font-weight:600;margin-bottom:4px;">${header}</div>${lines.join("<br/>")}`;
      },
    },
    legend: {
      top: 0,
      right: 0,
      data: [SERIES_LABELS.newUsers, SERIES_LABELS.dau],
      textStyle: {
        color: CHART_PALETTE.axisLabel,
      },
    },
    grid: {
      top: 40,
      right: 16,
      bottom: 16,
      left: 16,
      containLabel: true,
    },
    xAxis: {
      type: "category",
      data: axisLabels,
      axisTick: { alignWithLabel: true },
      axisLine: { lineStyle: { color: CHART_PALETTE.axisLine } },
      axisLabel: { color: CHART_PALETTE.axisLabel },
    },
    yAxis: {
      type: "value",
      minInterval: 1,
      axisLabel: { color: CHART_PALETTE.axisLabel },
      splitLine: { lineStyle: { color: CHART_PALETTE.splitLine, type: "dashed" } },
    },
    series: [
      {
        name: SERIES_LABELS.newUsers,
        type: "bar",
        barMaxWidth: 28,
        itemStyle: {
          borderRadius: [6, 6, 0, 0],
        },
        data: newUsersSeries,
      },
      {
        name: SERIES_LABELS.dau,
        type: "line",
        smooth: true,
        symbol: "circle",
        symbolSize: 7,
        lineStyle: { width: 2.5 },
        areaStyle: {
          color: {
            type: "linear",
            x: 0,
            y: 0,
            x2: 0,
            y2: 1,
            colorStops: [
              { offset: 0, color: CHART_PALETTE.dauAreaTop },
              { offset: 1, color: CHART_PALETTE.dauAreaBottom },
            ],
          },
        },
        data: dauSeries,
      },
    ],
  };
}

export function describeOverviewError(error: unknown): OverviewErrorState {
  if (isApiError(error)) {
    if (
      error.httpStatus === 401 ||
      error.code === AUTH_ERROR_CODES.UNAUTHORIZED ||
      error.code === AUTH_ERROR_CODES.SESSION_EXPIRED
    ) {
      return {
        kind: "unauthenticated",
        title: "请先登录管理后台",
        detail: "当前会话缺失或已失效，请使用具备后台权限的管理员账号登录后再查看统计看板。",
        traceId: error.traceId,
      };
    }
    if (
      error.httpStatus === 403 ||
      error.code === AUTH_ERROR_CODES.ADMIN_ACCESS_DENIED ||
      error.code === AUTH_ERROR_CODES.FORBIDDEN ||
      error.code === AUTH_ERROR_CODES.ACCOUNT_BANNED
    ) {
      return {
        kind: "forbidden",
        title: "无权查看活跃统计",
        detail: "当前账号缺少后台准入（admin:access）或统计查看（admin:stat:view）权限。",
        traceId: error.traceId,
      };
    }
    return {
      kind: "failed",
      title: "统计数据加载失败",
      detail: error.message,
      traceId: error.traceId,
    };
  }
  return {
    kind: "failed",
    title: "无法连接后端服务",
    detail: "请检查后端服务是否已启动，或稍后点击重试。",
  };
}
