<script setup lang="ts">
import { RefreshCw } from "@lucide/vue";
import { health, isApiError } from "@landfall/shared";
import {
  Badge,
  Button,
  Card,
  CardContent,
  CardDescription,
  CardFooter,
  CardHeader,
  CardTitle,
  Skeleton,
} from "@landfall/ui";
import { useQuery } from "@tanstack/vue-query";
import { AuthAccountMenu } from "@/features/auth";

const healthQuery = useQuery({
  queryKey: ["public", "health"] as const,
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
          <CardTitle>见屿 Landfall · 用户端基座</CardTitle>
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
          Vue 3 + Vue Query + Pinia + Tailwind v4 + @landfall/ui + @landfall/shared 已就绪
        </CardDescription>
      </CardHeader>
      <CardContent class="space-y-4 text-sm">
        <div class="rounded-lg border border-border bg-muted/30 p-3">
          <AuthAccountMenu />
        </div>
        <Skeleton v-if="healthQuery.isPending.value" class="h-10 w-full" />
        <p v-else-if="healthQuery.isSuccess.value" class="text-muted-foreground">
          已通过生成客户端连通 <code class="font-mono">/api/v1/public/health</code>（服务端时间：
          {{ healthQuery.data.value?.timestamp }}）。
        </p>
        <p v-else class="text-destructive">
          {{ formatErrorMessage(healthQuery.error.value) }}
        </p>
      </CardContent>
      <CardFooter>
        <Button
          type="button"
          variant="outline"
          :disabled="healthQuery.isFetching.value"
          @click="healthQuery.refetch()"
        >
          <RefreshCw class="size-4" aria-hidden="true" />
          重新检测后端连通性
        </Button>
      </CardFooter>
    </Card>
  </main>
</template>
