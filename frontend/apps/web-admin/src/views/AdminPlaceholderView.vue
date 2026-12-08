<script setup lang="ts">
import { BarChart3, RefreshCw, ShieldAlert } from "@lucide/vue";
import { health, isApiError } from "@landfall/shared";
import {
  Badge,
  Button,
  buttonVariants,
  Card,
  CardContent,
  CardDescription,
  CardFooter,
  CardHeader,
  CardTitle,
  Skeleton,
} from "@landfall/ui";
import { useQuery } from "@tanstack/vue-query";
import { RouterLink } from "vue-router";

const healthQuery = useQuery({
  queryKey: ["admin", "health"] as const,
  queryFn: () => health(),
});

function formatErrorMessage(error: unknown): string {
  if (isApiError(error)) {
    return error.traceId ? `${error.message}（traceId: ${error.traceId}）` : error.message;
  }
  return "无法连接后端服务";
}
</script>

<template>
  <main class="flex min-h-screen items-center justify-center bg-background p-6">
    <Card class="w-full max-w-md">
      <CardHeader>
        <div class="flex items-center justify-between gap-2">
          <CardTitle>见屿 Landfall · 管理后台基座</CardTitle>
          <Badge :variant="healthQuery.isSuccess.value ? 'default' : 'secondary'">
            {{
              healthQuery.isPending.value
                ? "检测中"
                : healthQuery.data.value
                  ? `后端 ${healthQuery.data.value.status}`
                  : "后端离线"
            }}
          </Badge>
        </div>
        <CardDescription>
          独立管理后台应用壳已就绪（Token 存储与用户端隔离），待接入登录页与统计看板
        </CardDescription>
      </CardHeader>
      <CardContent class="space-y-3 text-sm">
        <Skeleton v-if="healthQuery.isPending.value" class="h-10 w-full" />
        <p v-else-if="healthQuery.isSuccess.value" class="text-muted-foreground">
          已通过生成客户端连通 <code class="font-mono">/api/v1/public/health</code>（服务端时间：
          {{ healthQuery.data.value?.timestamp }}）。
        </p>
        <p v-else class="text-destructive">
          {{ formatErrorMessage(healthQuery.error.value) }}
        </p>
      </CardContent>
      <CardFooter class="flex flex-wrap items-center justify-between gap-2">
        <Button
          type="button"
          variant="outline"
          :disabled="healthQuery.isFetching.value"
          @click="healthQuery.refetch()"
        >
          <RefreshCw class="size-4" aria-hidden="true" />
          重新检测后端连通性
        </Button>
        <div class="flex flex-wrap items-center gap-2">
          <RouterLink to="/words" :class="buttonVariants({ variant: 'secondary' })">
            <ShieldAlert class="size-4" aria-hidden="true" />
            进入敏感词库管理
          </RouterLink>
          <RouterLink to="/dashboard" :class="buttonVariants({ variant: 'default' })">
            <BarChart3 class="size-4" aria-hidden="true" />
            进入活跃统计看板
          </RouterLink>
        </div>
      </CardFooter>
    </Card>
  </main>
</template>
