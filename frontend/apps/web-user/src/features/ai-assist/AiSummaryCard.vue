<script setup lang="ts">
import { isApiError, type AiPostSummaryResp } from "@landfall/shared";
import { Button, Skeleton } from "@landfall/ui";
import { MessageSquareText, RefreshCw, Sparkles } from "@lucide/vue";
import { ref, watch } from "vue";
import { useAuthSessionStore } from "@/stores/auth-session";
import { describeAiError, type AiErrorNotice } from "./ai-helpers";
import { usePostSummaryMutation } from "./queries";

const props = defineProps<{
  postId: string;
}>();

const authSession = useAuthSessionStore();
const summaryMutation = usePostSummaryMutation();

const summary = ref<AiPostSummaryResp | null>(null);
const notice = ref<AiErrorNotice | null>(null);
const isGenerating = ref(false);
let requestGeneration = 0;

watch(
  [() => props.postId, () => authSession.token],
  () => {
    requestGeneration += 1;
    summary.value = null;
    notice.value = null;
    isGenerating.value = false;
  },
  { flush: "sync" },
);

async function handleGenerateSummary(): Promise<void> {
  notice.value = null;
  const token = authSession.token;
  if (!token) {
    authSession.openAuthDialog("login", "登录后即可生成 AI 正文与评论双总结");
    return;
  }

  const postId = props.postId;
  const generation = requestGeneration;
  const isCurrentRequest = () =>
    generation === requestGeneration && postId === props.postId && token === authSession.token;
  isGenerating.value = true;

  try {
    const nextSummary = await summaryMutation.mutateAsync(postId);
    if (!isCurrentRequest()) return;
    summary.value = nextSummary;
  } catch (error) {
    if (!isCurrentRequest()) return;
    if (isApiError(error) && (error.code === 20001 || error.code === 20006)) {
      return;
    }
    notice.value = describeAiError(error);
  } finally {
    if (isCurrentRequest()) {
      isGenerating.value = false;
    }
  }
}
</script>

<template>
  <section
    aria-label="AI 正文与评论双总结"
    class="flex flex-col gap-3 rounded-lg border border-border bg-muted/25 p-4"
    data-testid="ai-summary-card"
  >
    <div class="flex flex-wrap items-center justify-between gap-2">
      <div class="flex items-center gap-2">
        <Sparkles class="size-4 text-brand" aria-hidden="true" />
        <h2 class="text-sm font-medium text-foreground">AI 双总结（正文提炼 + 评论观点）</h2>
      </div>

      <Button
        type="button"
        size="sm"
        variant="outline"
        :disabled="isGenerating"
        @click="handleGenerateSummary"
      >
        <RefreshCw
          v-if="summary"
          :class="['size-3.5', isGenerating ? 'animate-spin' : '']"
          aria-hidden="true"
        />
        <Sparkles v-else class="size-3.5" aria-hidden="true" />
        {{ isGenerating ? "正在总结…" : summary ? "重新生成" : "生成 AI 总结" }}
      </Button>
    </div>

    <div v-if="isGenerating" class="space-y-2">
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
        <span class="text-xs font-medium text-muted-foreground">正文总结</span>
        <p class="whitespace-pre-line leading-relaxed text-foreground">{{ summary.postSummary }}</p>
      </div>

      <div class="flex flex-col gap-1 border-t border-border/60 pt-2.5">
        <div class="flex items-center gap-1.5 text-xs font-medium text-muted-foreground">
          <MessageSquareText class="size-3.5" aria-hidden="true" />
          <span>评论总结</span>
        </div>
        <p class="whitespace-pre-line leading-relaxed text-foreground">
          {{ summary.commentSummary }}
        </p>
      </div>
    </div>

    <p v-else class="text-xs text-muted-foreground">
      点击「生成 AI 总结」，即可按需提炼作品正文与当前可见评论区的讨论要点。
    </p>
  </section>
</template>
