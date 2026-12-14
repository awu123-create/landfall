<script setup lang="ts">
import { isApiError, type AiPostSummaryResp } from "@landfall/shared";
import { Badge, Button, Skeleton } from "@landfall/ui";
import { MessageSquareText, RefreshCw, Sparkles } from "@lucide/vue";
import { ref, watch } from "vue";
import { useAuthSessionStore } from "@/stores/auth-session";
import { describeAiError, type AiErrorNotice } from "./ai-helpers";
import { usePostSummaryMutation } from "./queries";

const props = defineProps<{
  postId: string;
}>();

const authSession = useAuthSessionStore();
const summaryMutation = usePostSummaryMutation(() => props.postId);

const summary = ref<AiPostSummaryResp | null>(null);
const notice = ref<AiErrorNotice | null>(null);

watch(
  () => props.postId,
  () => {
    summary.value = null;
    notice.value = null;
  },
);

async function handleGenerateSummary(): Promise<void> {
  notice.value = null;
  if (!authSession.token) {
    authSession.openAuthDialog("login", "登录后即可生成 AI 正文与评论双总结");
    return;
  }

  try {
    summary.value = await summaryMutation.mutateAsync();
  } catch (error) {
    if (isApiError(error) && (error.code === 20001 || error.code === 20006)) {
      return;
    }
    notice.value = describeAiError(error);
  }
}
</script>

<template>
  <section
    aria-label="AI 作品与评论双总结"
    class="flex flex-col gap-3 rounded-lg border border-border bg-muted/25 p-4"
    data-testid="ai-summary-card"
  >
    <div class="flex flex-wrap items-center justify-between gap-2">
      <div class="flex items-center gap-2">
        <Sparkles class="size-4 text-brand" aria-hidden="true" />
        <h2 class="text-sm font-medium text-foreground">AI 双总结（正文提炼 + 评论观点）</h2>
        <Badge v-if="summary" variant="secondary" class="text-xs font-normal">
          今日剩余 {{ summary.remainingDailyQuota }} 次
        </Badge>
      </div>

      <Button
        type="button"
        size="sm"
        variant="outline"
        :disabled="summaryMutation.isPending.value"
        @click="handleGenerateSummary"
      >
        <RefreshCw
          v-if="summary"
          :class="['size-3.5', summaryMutation.isPending.value ? 'animate-spin' : '']"
          aria-hidden="true"
        />
        <Sparkles v-else class="size-3.5" aria-hidden="true" />
        {{ summaryMutation.isPending.value ? "正在总结…" : summary ? "重新生成" : "生成 AI 总结" }}
      </Button>
    </div>

    <div v-if="summaryMutation.isPending.value" class="space-y-2">
      <Skeleton class="h-4 w-3/4" />
      <Skeleton class="h-4 w-full" />
      <Skeleton class="h-4 w-2/3" />
    </div>

    <p
      v-else-if="notice"
      role="alert"
      data-testid="ai-summary-notice"
      :class="
        notice.kind === 'error'
          ? 'rounded-md border border-destructive/30 bg-destructive/5 px-3 py-2 text-xs text-destructive'
          : 'rounded-md border border-amber-300/60 bg-amber-50/70 px-3 py-2 text-xs text-amber-900 dark:bg-amber-950/30 dark:text-amber-200'
      "
    >
      {{ notice.message }}
    </p>

    <div v-else-if="summary" class="flex flex-col gap-3 text-sm" data-testid="ai-summary-content">
      <div class="flex flex-col gap-1">
        <span class="text-xs font-medium text-muted-foreground">正文提炼</span>
        <p class="leading-relaxed text-foreground">{{ summary.contentSummary }}</p>
      </div>

      <div class="flex flex-col gap-1 border-t border-border/60 pt-2.5">
        <div class="flex items-center gap-1.5 text-xs font-medium text-muted-foreground">
          <MessageSquareText class="size-3.5" aria-hidden="true" />
          <span>评论观点（已分析 {{ summary.analyzedCommentCount }} 条公开评论）</span>
        </div>
        <p class="leading-relaxed text-foreground">{{ summary.commentSummary }}</p>
      </div>

      <div
        v-if="summary.highlights.length > 0"
        class="flex flex-col gap-1 border-t border-border/60 pt-2.5"
      >
        <span class="text-xs font-medium text-muted-foreground">讨论要点</span>
        <ul class="list-disc space-y-1 pl-4 text-xs text-foreground/90">
          <li v-for="(item, index) in summary.highlights" :key="index">{{ item }}</li>
        </ul>
      </div>

      <p class="text-[11px] text-muted-foreground">模型：{{ summary.model }}</p>
    </div>

    <p v-else class="text-xs text-muted-foreground">
      点击「生成 AI 总结」，即可一键提炼作品正文与当前公开评论区讨论重点。
    </p>
  </section>
</template>
