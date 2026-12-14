<script setup lang="ts">
import {
  isApiError,
  type AiPublishAssistReqMode,
  type AiPublishAssistResp,
} from "@landfall/shared";
import { Badge, Button } from "@landfall/ui";
import { FileText, Sparkles, Tags, Wand2 } from "@lucide/vue";
import { computed, ref } from "vue";
import { useAuthSessionStore } from "@/stores/auth-session";
import { describeAiError, normalizeTagNames, type AiErrorNotice } from "./ai-helpers";
import { useAiQuotaQuery, usePublishAssistMutation } from "./queries";

const props = defineProps<{
  title: string;
  content: string;
  existingTags: string[];
  disabled?: boolean;
}>();

const emit = defineEmits<{
  "adopt-tag": [tag: string];
  "adopt-all-tags": [tags: string[]];
  "apply-polish": [payload: { title?: string; content?: string }];
  "append-summary": [summary: string];
}>();

const authSession = useAuthSessionStore();
const quotaEnabled = computed(() => Boolean(authSession.token));
const quotaQuery = useAiQuotaQuery(quotaEnabled);
const assistMutation = usePublishAssistMutation();

const result = ref<AiPublishAssistResp | null>(null);
const notice = ref<AiErrorNotice | null>(null);
const normalizedExistingTags = computed(() => normalizeTagNames(props.existingTags));

const remainingQuotaText = computed(() => {
  const dailyLimit = quotaQuery.data.value?.dailyLimit;
  const remaining = result.value?.remainingDailyQuota ?? quotaQuery.data.value?.remaining;
  if (remaining === undefined) {
    return null;
  }
  if (dailyLimit !== undefined) {
    return `今日剩余 ${remaining} / ${dailyLimit} 次`;
  }
  return `今日剩余 ${remaining} 次`;
});

async function runAssist(mode: AiPublishAssistReqMode): Promise<void> {
  notice.value = null;
  if (!authSession.token) {
    authSession.openAuthDialog("login", "登录后即可使用 AI 创作助手");
    return;
  }
  const trimmedTitle = props.title.trim();
  if (!trimmedTitle) {
    notice.value = {
      kind: "error",
      message: "请先填写作品标题，再使用 AI 创作助手。",
    };
    return;
  }

  try {
    result.value = await assistMutation.mutateAsync({
      title: trimmedTitle,
      content: props.content,
      existingTags: normalizedExistingTags.value,
      mode,
    });
  } catch (error) {
    if (isApiError(error) && (error.code === 20001 || error.code === 20006)) {
      return;
    }
    notice.value = describeAiError(error);
  }
}

function isTagAdopted(tag: string): boolean {
  return normalizedExistingTags.value.includes(tag.trim());
}

function handleApplyPolish(): void {
  if (!result.value) {
    return;
  }
  emit("apply-polish", {
    title: result.value.polishedTitle,
    content: result.value.polishedContent,
  });
}
</script>

<template>
  <section
    aria-label="AI 创作助手"
    class="flex flex-col gap-3 rounded-lg border border-border/80 bg-muted/30 p-3.5"
    data-testid="ai-publish-helper"
  >
    <div class="flex flex-wrap items-center justify-between gap-2">
      <div class="flex items-center gap-2">
        <Sparkles class="size-4 text-brand" aria-hidden="true" />
        <span class="text-sm font-medium text-foreground">AI 创作助手</span>
        <Badge v-if="remainingQuotaText" variant="secondary" class="text-xs font-normal">
          {{ remainingQuotaText }}
        </Badge>
      </div>

      <div class="flex flex-wrap items-center gap-1.5">
        <Button
          type="button"
          size="sm"
          variant="secondary"
          :disabled="disabled || assistMutation.isPending.value"
          @click="runAssist('ALL')"
        >
          <Sparkles class="size-3.5" aria-hidden="true" />
          {{ assistMutation.isPending.value ? "生成中…" : "一键辅助" }}
        </Button>
        <Button
          type="button"
          size="sm"
          variant="outline"
          :disabled="disabled || assistMutation.isPending.value"
          @click="runAssist('TAGS')"
        >
          <Tags class="size-3.5" aria-hidden="true" />
          推荐标签
        </Button>
        <Button
          type="button"
          size="sm"
          variant="outline"
          :disabled="disabled || assistMutation.isPending.value"
          @click="runAssist('POLISH')"
        >
          <Wand2 class="size-3.5" aria-hidden="true" />
          润色文案
        </Button>
        <Button
          type="button"
          size="sm"
          variant="outline"
          :disabled="disabled || assistMutation.isPending.value"
          @click="runAssist('SUMMARY')"
        >
          <FileText class="size-3.5" aria-hidden="true" />
          生成摘要
        </Button>
      </div>
    </div>

    <p
      v-if="notice"
      role="alert"
      data-testid="ai-publish-notice"
      :class="
        notice.kind === 'error'
          ? 'rounded-md border border-destructive/30 bg-destructive/5 px-3 py-2 text-xs text-destructive'
          : 'rounded-md border border-amber-300/60 bg-amber-50/70 px-3 py-2 text-xs text-amber-900 dark:bg-amber-950/30 dark:text-amber-200'
      "
    >
      {{ notice.message }}
    </p>

    <div
      v-if="result"
      class="flex flex-col gap-3 rounded-md border border-border/70 bg-background p-3 text-xs"
      data-testid="ai-publish-result"
    >
      <div v-if="result.suggestedTags.length > 0" class="flex flex-col gap-2">
        <div class="flex items-center justify-between gap-2">
          <span class="font-medium text-foreground">推荐标签（点击采纳）</span>
          <Button
            type="button"
            size="sm"
            variant="ghost"
            class="h-7 px-2 text-xs"
            @click="emit('adopt-all-tags', result.suggestedTags)"
          >
            全部采纳
          </Button>
        </div>
        <div class="flex flex-wrap gap-1.5">
          <button
            v-for="tag in result.suggestedTags"
            :key="tag"
            type="button"
            :disabled="isTagAdopted(tag)"
            class="rounded-full border border-border px-2.5 py-1 text-xs transition hover:border-brand hover:text-brand disabled:cursor-default disabled:bg-brand-soft disabled:text-brand"
            @click="emit('adopt-tag', tag)"
          >
            {{ isTagAdopted(tag) ? `已添 #${tag}` : `+ #${tag}` }}
          </button>
        </div>
      </div>

      <div
        v-if="result.polishedTitle || result.polishedContent"
        class="flex flex-col gap-1.5 border-t border-border/60 pt-2.5"
      >
        <div class="flex items-center justify-between gap-2">
          <span class="font-medium text-foreground">润色建议</span>
          <Button
            type="button"
            size="sm"
            variant="ghost"
            class="h-7 px-2 text-xs"
            @click="handleApplyPolish"
          >
            应用润色到标题与正文
          </Button>
        </div>
        <p v-if="result.polishedTitle" class="font-medium text-foreground">
          标题：{{ result.polishedTitle }}
        </p>
        <p v-if="result.polishedContent" class="whitespace-pre-line text-muted-foreground">
          {{ result.polishedContent }}
        </p>
      </div>

      <div v-if="result.summary" class="flex flex-col gap-1.5 border-t border-border/60 pt-2.5">
        <div class="flex items-center justify-between gap-2">
          <span class="font-medium text-foreground">作品摘要</span>
          <Button
            type="button"
            size="sm"
            variant="ghost"
            class="h-7 px-2 text-xs"
            @click="emit('append-summary', result.summary)"
          >
            追加摘要到正文
          </Button>
        </div>
        <p class="leading-relaxed text-muted-foreground">{{ result.summary }}</p>
      </div>

      <p class="text-[11px] text-muted-foreground">模型：{{ result.model }}</p>
    </div>
  </section>
</template>
