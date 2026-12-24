import {
  AUTH_ERROR_CODES,
  isApiError,
  type ActiveUserStatResp,
  type ContentTypeStatResp,
  type DailyStatResp,
  type TagStatResp,
  type TopRatedPostStatResp,
} from "@landfall/shared";
import type { BarSeriesOption, LineSeriesOption, PieSeriesOption } from "echarts/charts";
import type {
  GridComponentOption,
  LegendComponentOption,
  TooltipComponentOption,
} from "echarts/components";
import type { ComposeOption } from "echarts/core";

export type DashboardChartOption = ComposeOption<
  | BarSeriesOption
  | LineSeriesOption
  | PieSeriesOption
  | GridComponentOption
  | TooltipComponentOption
  | LegendComponentOption
>;

export interface SevenDaySummary {
  totalNewUsers: number;
  totalNewPosts: number;
  peakDau: number;
}

export interface ContentTypeSummary {
  total: number;
  dominantLabel: string | null;
}

export interface OverviewErrorState {
  kind: "unauthenticated" | "forbidden" | "failed";
  title: string;
  detail: string;
  traceId?: string;
}

const SERIES_LABELS = {
  newUsers: "新增注册",
  newPosts: "新增有效公开作品",
  dau: "日活 (DAU)",
} as const;

const CONTENT_TYPE_LABELS: Readonly<Record<string, string>> = {
  TEXT: "纯文本",
  IMAGE: "多图图文",
  VIDEO: "短视频",
};

const CONTENT_TYPE_COLORS: Readonly<Record<string, string>> = {
  TEXT: "#3b82f6",
  IMAGE: "#10b981",
  VIDEO: "#f59e0b",
};

const CHART_PALETTE = {
  newUsersBar: "#3b82f6",
  newPostsLine: "#f59e0b",
  activeUsersBar: "#6366f1",
  dauLine: "#0f766e",
  dauAreaTop: "rgba(15, 118, 110, 0.22)",
  dauAreaBottom: "rgba(15, 118, 110, 0.02)",
  topTagsBar: "#0d9488",
  topRatedBar: "#f59e0b",
  axisLabel: "#64748b",
  axisLine: "#cbd5e1",
  splitLine: "#e2e8f0",
} as const;

const ISO_DATE_RE = /^\d{4}-(\d{2})-(\d{2})$/;

function escapeHtml(value: string): string {
  return value
    .replaceAll("&", "&amp;")
    .replaceAll("<", "&lt;")
    .replaceAll(">", "&gt;")
    .replaceAll('"', "&quot;")
    .replaceAll("'", "&#39;");
}

export function formatAxisDate(isoDate: string): string {
  const match = ISO_DATE_RE.exec(isoDate);
  if (!match) {
    return isoDate;
  }
  return `${match[1]}/${match[2]}`;
}

export function formatContentTypeLabel(contentType: string): string {
  return CONTENT_TYPE_LABELS[contentType] ?? contentType;
}

export function truncateChartLabel(text: string, maxLength = 12): string {
  const chars = Array.from(text);
  if (chars.length <= maxLength) {
    return text;
  }
  return `${chars.slice(0, Math.max(1, maxLength - 1)).join("")}…`;
}

export function summarizeSevenDayWindow(trends: readonly DailyStatResp[]): SevenDaySummary {
  let totalNewUsers = 0;
  let totalNewPosts = 0;
  let peakDau = 0;
  for (const item of trends) {
    totalNewUsers += item.newUsers;
    totalNewPosts += item.postCount;
    if (item.dau > peakDau) {
      peakDau = item.dau;
    }
  }
  return { totalNewUsers, totalNewPosts, peakDau };
}

export function summarizeContentTypeDistribution(
  distribution: readonly ContentTypeStatResp[],
): ContentTypeSummary {
  let total = 0;
  let best: ContentTypeStatResp | null = null;
  for (const item of distribution) {
    total += item.count;
    if (item.count > 0 && (!best || item.count > best.count)) {
      best = item;
    }
  }
  return {
    total,
    dominantLabel: best ? formatContentTypeLabel(best.contentType) : null,
  };
}

export function buildActivityTrendChartOption(
  trends: readonly DailyStatResp[],
): DashboardChartOption {
  const fullDates = trends.map((item) => item.date);
  const axisLabels = fullDates.map(formatAxisDate);
  const newUsersSeries = trends.map((item) => item.newUsers);
  const newPostsSeries = trends.map((item) => item.postCount);
  const dauSeries = trends.map((item) => item.dau);

  return {
    color: [CHART_PALETTE.newUsersBar, CHART_PALETTE.newPostsLine, CHART_PALETTE.dauLine],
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
        const header = escapeHtml(fullDates[index] ?? first.name ?? "");
        const lines = items.map((entry) => {
          const marker = typeof entry.marker === "string" ? entry.marker : "";
          const label = escapeHtml(entry.seriesName ?? "");
          const count = typeof entry.value === "number" ? entry.value.toLocaleString("zh-CN") : "0";
          const unit = entry.seriesName === SERIES_LABELS.newPosts ? "篇" : "人";
          return `${marker}${label}：<strong>${count}</strong> ${unit}`;
        });
        return `<div style="font-weight:600;margin-bottom:4px;">${header}</div>${lines.join("<br/>")}`;
      },
    },
    legend: {
      top: 0,
      right: 0,
      data: [SERIES_LABELS.newUsers, SERIES_LABELS.newPosts, SERIES_LABELS.dau],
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
        name: SERIES_LABELS.newPosts,
        type: "line",
        smooth: true,
        symbol: "circle",
        symbolSize: 7,
        lineStyle: { width: 2.5 },
        data: newPostsSeries,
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

export function buildContentTypePieOption(
  distribution: readonly ContentTypeStatResp[],
): DashboardChartOption {
  const pieData = distribution.map((item) => ({
    name: formatContentTypeLabel(item.contentType),
    value: item.count,
    itemStyle: {
      color: CONTENT_TYPE_COLORS[item.contentType] ?? CHART_PALETTE.newUsersBar,
    },
  }));

  return {
    tooltip: {
      trigger: "item",
      formatter: (rawParams) => {
        const entry = Array.isArray(rawParams) ? rawParams[0] : rawParams;
        if (!entry) {
          return "";
        }
        const marker = typeof entry.marker === "string" ? entry.marker : "";
        const label = escapeHtml(entry.name ?? "");
        const count = typeof entry.value === "number" ? entry.value.toLocaleString("zh-CN") : "0";
        const percent = typeof entry.percent === "number" ? entry.percent.toFixed(1) : "0.0";
        return `${marker}${label}：<strong>${count}</strong> 篇（${percent}%）`;
      },
    },
    legend: {
      bottom: 0,
      left: "center",
      textStyle: {
        color: CHART_PALETTE.axisLabel,
      },
    },
    series: [
      {
        name: "内容形态占比",
        type: "pie",
        radius: ["48%", "74%"],
        center: ["50%", "44%"],
        avoidLabelOverlap: true,
        itemStyle: {
          borderRadius: 6,
          borderColor: "#ffffff",
          borderWidth: 2,
        },
        label: {
          formatter: "{b} {d}%",
          color: CHART_PALETTE.axisLabel,
        },
        data: pieData,
      },
    ],
  };
}

export function buildTopTagsBarOption(topTags: readonly TagStatResp[]): DashboardChartOption {
  const fullNames = topTags.map((tag) => `#${tag.name}`);
  const axisLabels = topTags.map((tag) => `#${truncateChartLabel(tag.name, 14)}`);
  const values = topTags.map((tag) => tag.postCount);

  return {
    color: [CHART_PALETTE.topTagsBar],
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
        const name = escapeHtml(fullNames[index] ?? first.name ?? "");
        const marker = typeof first.marker === "string" ? first.marker : "";
        const count = typeof first.value === "number" ? first.value.toLocaleString("zh-CN") : "0";
        return `<div style="font-weight:600;margin-bottom:4px;">${name}</div>${marker}关联作品：<strong>${count}</strong> 篇`;
      },
    },
    grid: {
      top: 12,
      right: 36,
      bottom: 12,
      left: 12,
      containLabel: true,
    },
    xAxis: {
      type: "value",
      minInterval: 1,
      axisLabel: { color: CHART_PALETTE.axisLabel },
      splitLine: { lineStyle: { color: CHART_PALETTE.splitLine, type: "dashed" } },
    },
    yAxis: {
      type: "category",
      inverse: true,
      data: axisLabels,
      axisLine: { lineStyle: { color: CHART_PALETTE.axisLine } },
      axisLabel: { color: CHART_PALETTE.axisLabel },
    },
    series: [
      {
        name: "作品数",
        type: "bar",
        barMaxWidth: 22,
        itemStyle: {
          borderRadius: [0, 6, 6, 0],
        },
        label: {
          show: true,
          position: "right",
          color: CHART_PALETTE.axisLabel,
        },
        data: values,
      },
    ],
  };
}

export function buildTopRatedPostsChartOption(
  posts: readonly TopRatedPostStatResp[],
): DashboardChartOption {
  const axisLabels = posts.map(
    (post, index) => `${index + 1}. ${truncateChartLabel(post.title, 14)}`,
  );
  const scores = posts.map((post) => post.ratingAvg);

  return {
    color: [CHART_PALETTE.topRatedBar],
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
        const post = posts[index];
        if (!post) {
          return "";
        }
        const marker = typeof first.marker === "string" ? first.marker : "";
        const title = escapeHtml(post.title);
        const author = escapeHtml(post.authorNickname);
        const typeLabel = escapeHtml(formatContentTypeLabel(post.contentType));
        return [
          `<div style="font-weight:600;margin-bottom:4px;">${title}</div>`,
          `${marker}均分：<strong>${post.ratingAvg.toFixed(2)}</strong> / 5.00（${post.ratingCount.toLocaleString("zh-CN")} 人评分）`,
          `作者：${author} · ${typeLabel} · 点赞 ${post.likeCount.toLocaleString("zh-CN")}`,
        ].join("<br/>");
      },
    },
    grid: {
      top: 12,
      right: 44,
      bottom: 12,
      left: 12,
      containLabel: true,
    },
    xAxis: {
      type: "value",
      min: 0,
      max: 5,
      interval: 1,
      axisLabel: { color: CHART_PALETTE.axisLabel },
      splitLine: { lineStyle: { color: CHART_PALETTE.splitLine, type: "dashed" } },
    },
    yAxis: {
      type: "category",
      inverse: true,
      data: axisLabels,
      axisLine: { lineStyle: { color: CHART_PALETTE.axisLine } },
      axisLabel: { color: CHART_PALETTE.axisLabel },
    },
    series: [
      {
        name: "平均评分",
        type: "bar",
        barMaxWidth: 22,
        itemStyle: {
          borderRadius: [0, 6, 6, 0],
        },
        label: {
          show: true,
          position: "right",
          color: CHART_PALETTE.axisLabel,
          formatter: (params) =>
            typeof params.value === "number" ? params.value.toFixed(2) : "0.00",
        },
        data: scores,
      },
    ],
  };
}

export function buildActiveUsersChartOption(
  activeUsers: readonly ActiveUserStatResp[],
): DashboardChartOption {
  const axisLabels = activeUsers.map(
    (user, index) => `${index + 1}. ${truncateChartLabel(user.nickname, 14)}`,
  );
  const values = activeUsers.map((user) => user.actionCount);

  return {
    color: [CHART_PALETTE.activeUsersBar],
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
        const user = activeUsers[index];
        if (!user) {
          return "";
        }
        const marker = typeof first.marker === "string" ? first.marker : "";
        const nickname = escapeHtml(user.nickname);
        const count = user.actionCount.toLocaleString("zh-CN");
        return `<div style="font-weight:600;margin-bottom:4px;">${nickname}</div>${marker}近 7 日活跃：<strong>${count}</strong> 次`;
      },
    },
    grid: {
      top: 12,
      right: 44,
      bottom: 12,
      left: 12,
      containLabel: true,
    },
    xAxis: {
      type: "value",
      minInterval: 1,
      axisLabel: { color: CHART_PALETTE.axisLabel },
      splitLine: { lineStyle: { color: CHART_PALETTE.splitLine, type: "dashed" } },
    },
    yAxis: {
      type: "category",
      inverse: true,
      data: axisLabels,
      axisLine: { lineStyle: { color: CHART_PALETTE.axisLine } },
      axisLabel: { color: CHART_PALETTE.axisLabel },
    },
    series: [
      {
        name: "活跃次数",
        type: "bar",
        barMaxWidth: 22,
        itemStyle: {
          borderRadius: [0, 6, 6, 0],
        },
        label: {
          show: true,
          position: "right",
          color: CHART_PALETTE.axisLabel,
        },
        data: values,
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
