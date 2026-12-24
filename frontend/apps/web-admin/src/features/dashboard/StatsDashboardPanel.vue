<script setup lang="ts">
import {
  Activity,
  AlertCircle,
  Award,
  CalendarDays,
  FileText,
  Hash,
  PieChart,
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
import { computed } from "vue";
import EChartCanvas from "./EChartCanvas.vue";
import {
  buildActiveUsersChartOption,
  buildActivityTrendChartOption,
  buildContentTypePieOption,
  buildTopRatedPostsChartOption,
  buildTopTagsBarOption,
  describeOverviewError,
  formatContentTypeLabel,
  summarizeContentTypeDistribution,
  summarizeSevenDayWindow,
} from "./chart-options";
import { useStatOverviewQuery } from "./queries";

const overviewQuery = useStatOverviewQuery();

const overview = computed(() => overviewQuery.data.value ?? null);
const errorState = computed(() =>
  overviewQuery.isError.value ? describeOverviewError(overviewQuery.error.value) : null,
);
const sevenDaySummary = computed(() =>
  overview.value ? summarizeSevenDayWindow(overview.value.dailyTrends) : null,
);
const contentTypeSummary = computed(() =>
  overview.value ? summarizeContentTypeDistribution(overview.value.contentTypeDistribution) : null,
);
const activityTrendOption = computed(() =>
  overview.value ? buildActivityTrendChartOption(overview.value.dailyTrends) : null,
);
const contentTypePieOption = computed(() =>
  overview.value ? buildContentTypePieOption(overview.value.contentTypeDistribution) : null,
);
const topTagsBarOption = computed(() =>
  overview.value ? buildTopTagsBarOption(overview.value.topTags) : null,
);
const topRatedPostsOption = computed(() =>
  overview.value ? buildTopRatedPostsChartOption(overview.value.topRatedPosts) : null,
);
const activeUsersOption = computed(() =>
  overview.value ? buildActiveUsersChartOption(overview.value.activeUsers) : null,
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

function formatCount(value: number): string {
  return value.toLocaleString("zh-CN");
}

function formatShare(count: number, total: number): string {
  if (total <= 0) {
    return "0.0%";
  }
  return `${((count / total) * 100).toFixed(1)}%`;
}

function formatRating(value: number): string {
  return value.toFixed(2);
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
      <div class="grid grid-cols-1 gap-4 sm:grid-cols-2 lg:grid-cols-4" aria-label="指标加载中">
        <Card v-for="index in 4" :key="index">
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

      <div class="grid grid-cols-1 gap-6 lg:grid-cols-2">
        <Card v-for="index in 2" :key="index">
          <CardHeader class="space-y-2">
            <Skeleton class="h-5 w-36" />
            <Skeleton class="h-4 w-56" />
          </CardHeader>
          <CardContent>
            <Skeleton class="h-72 w-full" />
          </CardContent>
        </Card>
      </div>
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

    <template v-else-if="overview && sevenDaySummary && contentTypeSummary">
      <div class="grid grid-cols-1 gap-4 sm:grid-cols-2 lg:grid-cols-4">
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

        <Card>
          <CardHeader class="flex flex-row items-center justify-between space-y-0 pb-2">
            <CardTitle class="text-sm font-medium text-muted-foreground">有效作品总数</CardTitle>
            <FileText class="size-4 text-muted-foreground" aria-hidden="true" />
          </CardHeader>
          <CardContent>
            <p class="text-3xl font-bold tracking-tight tabular-nums text-foreground">
              {{ formatCount(overview.totalPosts) }}
            </p>
            <p class="mt-1 text-xs text-muted-foreground">
              累计已发布公开作品（不含私密、好友可见、已下架与已删除）
            </p>
          </CardContent>
        </Card>
      </div>

      <Card>
        <CardHeader class="flex flex-col gap-3 sm:flex-row sm:items-start sm:justify-between">
          <div class="space-y-1">
            <div class="flex items-center gap-2">
              <TrendingUp class="size-4 text-muted-foreground" aria-hidden="true" />
              <CardTitle>近 7 日新增注册、新增有效公开作品与活跃趋势</CardTitle>
            </div>
            <CardDescription>
              按 Asia/Shanghai 自然日汇总最近 7
              天新增注册、新增有效公开作品与活跃用户数（DAU）；新增有效公开作品指在对应自然日内创建、且当前仍为已发布公开的作品，缺失日自动补
              0
            </CardDescription>
          </div>
          <div class="flex flex-wrap items-center gap-2">
            <Badge variant="secondary">
              7 日新增 {{ formatCount(sevenDaySummary.totalNewUsers) }} 人
            </Badge>
            <Badge variant="secondary">
              7 日新增有效公开作品 {{ formatCount(sevenDaySummary.totalNewPosts) }} 篇
            </Badge>
            <Badge variant="outline">
              峰值 DAU {{ formatCount(sevenDaySummary.peakDau) }} 人
            </Badge>
          </div>
        </CardHeader>
        <CardContent class="space-y-5">
          <EChartCanvas
            v-if="activityTrendOption"
            :option="activityTrendOption"
            label="近 7 日新增注册、新增有效公开作品与日活趋势图"
          />

          <div class="overflow-x-auto rounded-lg border border-border">
            <table class="w-full text-left text-sm" aria-label="近 7 日活跃统计明细">
              <thead class="bg-muted/50 text-xs text-muted-foreground">
                <tr>
                  <th scope="col" class="px-4 py-2.5 font-medium">日期</th>
                  <th scope="col" class="px-4 py-2.5 text-right font-medium">新增注册</th>
                  <th scope="col" class="px-4 py-2.5 text-right font-medium">新增有效公开作品</th>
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
                    {{ formatCount(point.postCount) }}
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

      <div class="grid grid-cols-1 gap-6 lg:grid-cols-2">
        <Card>
          <CardHeader class="flex flex-col gap-3 sm:flex-row sm:items-start sm:justify-between">
            <div class="space-y-1">
              <div class="flex items-center gap-2">
                <PieChart class="size-4 text-muted-foreground" aria-hidden="true" />
                <CardTitle>内容类型占比</CardTitle>
              </div>
              <CardDescription
                >已发布公开作品按纯文本、多图图文与短视频形态的实时分布</CardDescription
              >
            </div>
            <Badge v-if="contentTypeSummary.dominantLabel" variant="outline">
              主力形态：{{ contentTypeSummary.dominantLabel }}
            </Badge>
          </CardHeader>
          <CardContent class="space-y-4">
            <template v-if="contentTypeSummary.total > 0 && contentTypePieOption">
              <EChartCanvas
                :option="contentTypePieOption"
                label="内容类型占比饼图"
                height-class="h-72"
              />
              <div class="grid grid-cols-3 gap-2">
                <div
                  v-for="item in overview.contentTypeDistribution"
                  :key="item.contentType"
                  class="rounded-md border border-border bg-muted/30 px-3 py-2 text-center"
                >
                  <p class="text-xs text-muted-foreground">
                    {{ formatContentTypeLabel(item.contentType) }}
                  </p>
                  <p class="mt-0.5 text-base font-semibold tabular-nums text-foreground">
                    {{ formatCount(item.count) }}
                  </p>
                  <p class="text-xs tabular-nums text-muted-foreground">
                    {{ formatShare(item.count, contentTypeSummary.total) }}
                  </p>
                </div>
              </div>
            </template>
            <div
              v-else
              class="flex h-72 items-center justify-center rounded-lg border border-dashed border-border text-sm text-muted-foreground"
            >
              暂无已发布公开作品数据
            </div>
          </CardContent>
        </Card>

        <Card>
          <CardHeader class="flex flex-col gap-3 sm:flex-row sm:items-start sm:justify-between">
            <div class="space-y-1">
              <div class="flex items-center gap-2">
                <Hash class="size-4 text-muted-foreground" aria-hidden="true" />
                <CardTitle>热门标签分布</CardTitle>
              </div>
              <CardDescription>关联已发布公开作品数最多的 Top 10 标签排行</CardDescription>
            </div>
            <Badge variant="secondary">共 {{ overview.topTags.length }} 个热门标签</Badge>
          </CardHeader>
          <CardContent>
            <EChartCanvas
              v-if="overview.topTags.length > 0 && topTagsBarOption"
              :option="topTagsBarOption"
              label="热门标签分布条形图"
              height-class="h-72"
            />
            <div
              v-else
              class="flex h-72 items-center justify-center rounded-lg border border-dashed border-border text-sm text-muted-foreground"
            >
              暂无关联标签的已发布公开作品
            </div>
          </CardContent>
        </Card>
      </div>

      <Card>
        <CardHeader class="flex flex-col gap-3 sm:flex-row sm:items-start sm:justify-between">
          <div class="space-y-1">
            <div class="flex items-center gap-2">
              <Award class="size-4 text-muted-foreground" aria-hidden="true" />
              <CardTitle>高分作品榜</CardTitle>
            </div>
            <CardDescription>
              按平均评分、评分人数与累计点赞数综合排序的已发布公开作品（仅含已有评分作品）
            </CardDescription>
          </div>
          <Badge variant="outline">Top {{ overview.topRatedPosts.length }}</Badge>
        </CardHeader>
        <CardContent class="space-y-5">
          <template v-if="overview.topRatedPosts.length > 0 && topRatedPostsOption">
            <EChartCanvas
              :option="topRatedPostsOption"
              label="高分作品评分排行图"
              height-class="h-72"
            />

            <div class="overflow-x-auto rounded-lg border border-border">
              <table class="w-full text-left text-sm" aria-label="高分作品排行榜">
                <thead class="bg-muted/50 text-xs text-muted-foreground">
                  <tr>
                    <th scope="col" class="px-4 py-2.5 font-medium">排名</th>
                    <th scope="col" class="px-4 py-2.5 font-medium">作品标题</th>
                    <th scope="col" class="px-4 py-2.5 font-medium">作者</th>
                    <th scope="col" class="px-4 py-2.5 font-medium">形态</th>
                    <th scope="col" class="px-4 py-2.5 text-right font-medium">平均评分</th>
                    <th scope="col" class="px-4 py-2.5 text-right font-medium">评分数</th>
                    <th scope="col" class="px-4 py-2.5 text-right font-medium">点赞数</th>
                  </tr>
                </thead>
                <tbody class="divide-y divide-border">
                  <tr v-for="(post, index) in overview.topRatedPosts" :key="post.postId">
                    <td class="px-4 py-2 font-mono text-xs font-semibold text-muted-foreground">
                      #{{ index + 1 }}
                    </td>
                    <td class="max-w-xs truncate px-4 py-2 font-medium text-foreground">
                      {{ post.title }}
                    </td>
                    <td class="px-4 py-2 text-muted-foreground">
                      {{ post.authorNickname }}
                    </td>
                    <td class="px-4 py-2">
                      <Badge variant="secondary">
                        {{ formatContentTypeLabel(post.contentType) }}
                      </Badge>
                    </td>
                    <td class="px-4 py-2 text-right font-semibold tabular-nums text-foreground">
                      {{ formatRating(post.ratingAvg) }}
                    </td>
                    <td class="px-4 py-2 text-right tabular-nums text-muted-foreground">
                      {{ formatCount(post.ratingCount) }}
                    </td>
                    <td class="px-4 py-2 text-right tabular-nums text-muted-foreground">
                      {{ formatCount(post.likeCount) }}
                    </td>
                  </tr>
                </tbody>
              </table>
            </div>
          </template>
          <div
            v-else
            class="flex h-48 items-center justify-center rounded-lg border border-dashed border-border text-sm text-muted-foreground"
          >
            暂无已评分的已发布公开作品
          </div>
        </CardContent>
      </Card>

      <Card>
        <CardHeader class="flex flex-col gap-3 sm:flex-row sm:items-start sm:justify-between">
          <div class="space-y-1">
            <div class="flex items-center gap-2">
              <Users class="size-4 text-muted-foreground" aria-hidden="true" />
              <CardTitle>近 7 日活跃用户 Top 8</CardTitle>
            </div>
            <CardDescription>
              按最近 7 天累计发帖、互动与登录活跃行为次数排行的有效用户（不含已软删账号）
            </CardDescription>
          </div>
          <Badge variant="outline">Top {{ overview.activeUsers.length }}</Badge>
        </CardHeader>
        <CardContent class="space-y-5">
          <template v-if="overview.activeUsers.length > 0 && activeUsersOption">
            <EChartCanvas
              :option="activeUsersOption"
              label="近 7 日活跃用户排行图"
              height-class="h-64"
            />

            <div class="overflow-x-auto rounded-lg border border-border">
              <table class="w-full text-left text-sm" aria-label="近 7 日活跃用户排行榜">
                <thead class="bg-muted/50 text-xs text-muted-foreground">
                  <tr>
                    <th scope="col" class="px-4 py-2.5 font-medium">排名</th>
                    <th scope="col" class="px-4 py-2.5 font-medium">用户昵称</th>
                    <th scope="col" class="px-4 py-2.5 text-right font-medium">活跃行为次数</th>
                  </tr>
                </thead>
                <tbody class="divide-y divide-border">
                  <tr v-for="(user, index) in overview.activeUsers" :key="user.userId">
                    <td class="px-4 py-2 font-mono text-xs font-semibold text-muted-foreground">
                      #{{ index + 1 }}
                    </td>
                    <td class="max-w-xs truncate px-4 py-2 font-medium text-foreground">
                      {{ user.nickname }}
                    </td>
                    <td class="px-4 py-2 text-right tabular-nums text-foreground">
                      {{ formatCount(user.actionCount) }}
                    </td>
                  </tr>
                </tbody>
              </table>
            </div>
          </template>
          <div
            v-else
            class="flex h-48 items-center justify-center rounded-lg border border-dashed border-border text-sm text-muted-foreground"
          >
            暂无近 7 日活跃用户数据
          </div>
        </CardContent>
      </Card>
    </template>
  </section>
</template>
