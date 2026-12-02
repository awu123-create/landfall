<script setup lang="ts">
import {
  Activity,
  AlertCircle,
  CalendarDays,
  RefreshCw,
  TrendingUp,
  UserPlus,
  Users,
} from "@lucide/vue";
import {
  Badge,
  Button,
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
  Skeleton,
} from "@landfall/ui";
import { computed, onBeforeUnmount, ref, watch } from "vue";
import {
  buildActivityTrendChartOption,
  describeOverviewError,
  summarizeSevenDayWindow,
} from "./chart-options";
import { createTrendChart, type TrendChartInstance } from "./echarts-runtime";
import { useStatOverviewQuery } from "./queries";

const overviewQuery = useStatOverviewQuery();

const overview = computed(() => overviewQuery.data.value ?? null);
const errorState = computed(() =>
  overviewQuery.isError.value ? describeOverviewError(overviewQuery.error.value) : null,
);
const sevenDaySummary = computed(() =>
  overview.value ? summarizeSevenDayWindow(overview.value.dailyTrends) : null,
);
const updatedTimeLabel = computed(() => {
  const timestamp = overviewQuery.dataUpdatedAt.value;
  if (!timestamp) {
    return null;
  }
  return new Date(timestamp).toLocaleTimeString("zh-CN", {
    hour12: false,
    hour: "2-digit",
    minute: "2-digit",
    second: "2-digit",
  });
});

const chartContainer = ref<HTMLDivElement | null>(null);
let chartInstance: TrendChartInstance | null = null;
let resizeObserver: ResizeObserver | null = null;

function disposeChart(): void {
  resizeObserver?.disconnect();
  resizeObserver = null;
  chartInstance?.dispose();
  chartInstance = null;
}

function syncChart(): void {
  const el = chartContainer.value;
  const data = overview.value;
  if (!el || !data) {
    disposeChart();
    return;
  }
  if (!chartInstance) {
    chartInstance = createTrendChart(el);
    if (typeof ResizeObserver !== "undefined") {
      resizeObserver = new ResizeObserver(() => {
        chartInstance?.resize();
      });
      resizeObserver.observe(el);
    }
  }
  chartInstance.setOption(buildActivityTrendChartOption(data.dailyTrends), true);
}

watch([chartContainer, overview], () => syncChart(), { flush: "post", immediate: true });

onBeforeUnmount(() => {
  disposeChart();
});

function formatCount(value: number): string {
  return value.toLocaleString("zh-CN");
}

function handleRefresh(): void {
  void overviewQuery.refetch();
}
</script>

<template>
  <section class="space-y-6" aria-label="活跃统计看板">
    <header class="flex flex-col gap-3 sm:flex-row sm:items-center sm:justify-between">
      <div class="space-y-1">
        <div class="flex flex-wrap items-center gap-2">
          <h1 class="text-2xl font-semibold tracking-tight text-foreground">活跃统计看板</h1>
          <Badge :variant="overviewQuery.isFetching.value ? 'secondary' : 'outline'">
            {{ overviewQuery.isFetching.value ? "刷新中" : "实时统计" }}
          </Badge>
        </div>
        <p class="flex flex-wrap items-center gap-x-3 gap-y-1 text-sm text-muted-foreground">
          <span class="inline-flex items-center gap-1.5">
            <CalendarDays class="size-4" aria-hidden="true" />
            统计口径：Asia/Shanghai 自然日
          </span>
          <span v-if="overview">截至 {{ overview.asOfDate }}</span>
          <span v-if="updatedTimeLabel">最近更新 {{ updatedTimeLabel }}</span>
        </p>
      </div>

      <Button
        type="button"
        variant="outline"
        aria-label="刷新活跃统计数据"
        :disabled="overviewQuery.isFetching.value"
        @click="handleRefresh"
      >
        <RefreshCw
          class="size-4"
          :class="{ 'animate-spin': overviewQuery.isFetching.value }"
          aria-hidden="true"
        />
        刷新数据
      </Button>
    </header>

    <template v-if="overviewQuery.isPending.value">
      <div class="grid grid-cols-1 gap-4 sm:grid-cols-3" aria-label="指标加载中">
        <Card v-for="index in 3" :key="index">
          <CardHeader class="space-y-2 pb-2">
            <Skeleton class="h-4 w-24" />
            <Skeleton class="h-9 w-28" />
          </CardHeader>
          <CardContent>
            <Skeleton class="h-4 w-36" />
          </CardContent>
        </Card>
      </div>

      <Card>
        <CardHeader class="space-y-2">
          <Skeleton class="h-5 w-44" />
          <Skeleton class="h-4 w-72" />
        </CardHeader>
        <CardContent>
          <Skeleton class="h-80 w-full" />
        </CardContent>
      </Card>
    </template>

    <Card v-else-if="errorState" role="alert">
      <CardHeader>
        <div class="flex items-center gap-2 text-destructive">
          <AlertCircle class="size-5 shrink-0" aria-hidden="true" />
          <CardTitle>{{ errorState.title }}</CardTitle>
        </div>
        <CardDescription>{{ errorState.detail }}</CardDescription>
      </CardHeader>
      <CardContent class="flex flex-wrap items-center justify-between gap-3">
        <p v-if="errorState.traceId" class="font-mono text-xs text-muted-foreground">
          traceId: {{ errorState.traceId }}
        </p>
        <Button type="button" variant="outline" @click="handleRefresh">
          <RefreshCw class="size-4" aria-hidden="true" />
          重新加载
        </Button>
      </CardContent>
    </Card>

    <template v-else-if="overview && sevenDaySummary">
      <div class="grid grid-cols-1 gap-4 sm:grid-cols-3">
        <Card>
          <CardHeader class="flex flex-row items-center justify-between space-y-0 pb-2">
            <CardTitle class="text-sm font-medium text-muted-foreground">总用户数</CardTitle>
            <Users class="size-4 text-muted-foreground" aria-hidden="true" />
          </CardHeader>
          <CardContent>
            <p class="text-3xl font-bold tracking-tight tabular-nums text-foreground">
              {{ formatCount(overview.totalUsers) }}
            </p>
            <p class="mt-1 text-xs text-muted-foreground">累计有效账号（不含已软删用户）</p>
          </CardContent>
        </Card>

        <Card>
          <CardHeader class="flex flex-row items-center justify-between space-y-0 pb-2">
            <CardTitle class="text-sm font-medium text-muted-foreground">今日新增注册</CardTitle>
            <UserPlus class="size-4 text-muted-foreground" aria-hidden="true" />
          </CardHeader>
          <CardContent>
            <p class="text-3xl font-bold tracking-tight tabular-nums text-foreground">
              {{ formatCount(overview.todayNewUsers) }}
            </p>
            <p class="mt-1 text-xs text-muted-foreground">
              {{ overview.asOfDate }} 当日新注册账号数
            </p>
          </CardContent>
        </Card>

        <Card>
          <CardHeader class="flex flex-row items-center justify-between space-y-0 pb-2">
            <CardTitle class="text-sm font-medium text-muted-foreground">今日日活 (DAU)</CardTitle>
            <Activity class="size-4 text-muted-foreground" aria-hidden="true" />
          </CardHeader>
          <CardContent>
            <p class="text-3xl font-bold tracking-tight tabular-nums text-foreground">
              {{ formatCount(overview.todayDau) }}
            </p>
            <p class="mt-1 text-xs text-muted-foreground">
              {{ overview.asOfDate }} 当日活跃去重用户数
            </p>
          </CardContent>
        </Card>
      </div>

      <Card>
        <CardHeader class="flex flex-col gap-3 sm:flex-row sm:items-start sm:justify-between">
          <div class="space-y-1">
            <div class="flex items-center gap-2">
              <TrendingUp class="size-4 text-muted-foreground" aria-hidden="true" />
              <CardTitle>近 7 日注册与活跃趋势</CardTitle>
            </div>
            <CardDescription>
              按 Asia/Shanghai 自然日汇总最近 7 天新增注册与活跃用户数（DAU），缺失日自动补 0
            </CardDescription>
          </div>
          <div class="flex flex-wrap items-center gap-2">
            <Badge variant="secondary">
              7 日新增 {{ formatCount(sevenDaySummary.totalNewUsers) }} 人
            </Badge>
            <Badge variant="outline">
              峰值 DAU {{ formatCount(sevenDaySummary.peakDau) }} 人
            </Badge>
          </div>
        </CardHeader>
        <CardContent class="space-y-5">
          <div
            ref="chartContainer"
            class="h-80 w-full"
            role="img"
            aria-label="近 7 日新增注册与日活趋势图"
          />

          <div class="overflow-x-auto rounded-lg border border-border">
            <table class="w-full text-left text-sm" aria-label="近 7 日活跃统计明细">
              <thead class="bg-muted/50 text-xs text-muted-foreground">
                <tr>
                  <th scope="col" class="px-4 py-2.5 font-medium">日期</th>
                  <th scope="col" class="px-4 py-2.5 text-right font-medium">新增注册</th>
                  <th scope="col" class="px-4 py-2.5 text-right font-medium">日活 (DAU)</th>
                </tr>
              </thead>
              <tbody class="divide-y divide-border">
                <tr v-for="point in overview.dailyTrends" :key="point.date">
                  <td class="px-4 py-2 font-mono text-xs text-foreground">
                    {{ point.date }}
                    <Badge v-if="point.date === overview.asOfDate" variant="outline" class="ml-2">
                      今日
                    </Badge>
                  </td>
                  <td class="px-4 py-2 text-right tabular-nums text-foreground">
                    {{ formatCount(point.newUsers) }}
                  </td>
                  <td class="px-4 py-2 text-right tabular-nums text-foreground">
                    {{ formatCount(point.dau) }}
                  </td>
                </tr>
              </tbody>
            </table>
          </div>
        </CardContent>
      </Card>
    </template>
  </section>
</template>
