<script setup lang="ts">
import { isApiError, type AiPublishAssistResp } from "@landfall/shared";
import { Button } from "@landfall/ui";
import { Sparkles } from "@lucide/vue";
import { computed, ref, watch } from "vue";
import { useAuthSessionStore } from "@/stores/auth-session";
import {
  describeAiError,
  normalizeTagName,
  normalizeTagNames,
  type AiErrorNotice,
} from "./ai-helpers";
import { usePublishAssistMutation } from "./queries";

const props = defineProps<{
  title: string;
  content: string;
  existingTags: string[];
  disabled?: boolean;
}>();

const emit = defineEmits<{
  "adopt-tag": [tag: string];
  "adopt-all-tags": [tags: string[]];
  "adopt-polish": [polishedContent: string];
  "adopt-summary": [summary: string];
}>();

const authSession = useAuthSessionStore();
const assistMutation = usePublishAssistMutation();

const result = ref<AiPublishAssistResp | null>(null);
const notice = ref<AiErrorNotice | null>(null);
/** 本地上下文内的加载态：切号后旧请求在途也不该让新账号继续转圈并禁用按钮。 */
const isAssisting = ref(false);
const normalizedExistingTags = computed(() => normalizeTagNames(props.existingTags));
/** 请求代际：切号或再次生成都会递增，旧账号的慢响应不再写回。 */
let activeRequest = 0;

// 切号时立即清空展示；慢请求是否写回由响应时的 (requestSeq, token) 快照判定。
watch(
  () => authSession.token,
  () => {
    result.value = null;
    notice.value = null;
    isAssisting.value = false;
  },
);

async function runAssist(): Promise<void> {
  notice.value = null;
  if (!authSession.token) {
    authSession.openAuthDialog("login", "登录后即可使用 AI 创作助手");
    return;
  }
  const trimmedTitle = props.title.trim();
  const trimmedContent = props.content.trim();
  if (!trimmedTitle && !trimmedContent) {
    notice.value = {
      kind: "error",
      message: "请至少填写作品标题或正文，再使用 AI 创作助手。",
    };
    return;
  }

  const requestToken = authSession.token;
  const requestId = ++activeRequest;
  const isStale = (): boolean => requestId !== activeRequest || authSession.token !== requestToken;
  isAssisting.value = true;

  try {
    const response = await assistMutation.mutateAsync({
      title: trimmedTitle,
      content: trimmedContent,
      existingTags: normalizedExistingTags.value,
    });
    if (isStale()) return;
    result.value = response;
  } catch (error) {
    if (isStale()) return;
    if (isApiError(error) && (error.code === 20001 || error.code === 20006)) {
      return;
    }
    notice.value = describeAiError(error);
  } finally {
    if (!isStale()) isAssisting.value = false;
  }
}

function isTagAdopted(tag: string): boolean {
  return normalizedExistingTags.value.includes(normalizeTagName(tag));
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
        <span class="text-xs text-muted-foreground">生成候选建议，逐项手动采用，不自动覆盖</span>
      </div>

      <Button
        type="button"
        size="sm"
        variant="secondary"
        :disabled="disabled || isAssisting"
        @click="runAssist"
      >
        <Sparkles class="size-3.5" aria-hidden="true" />
        {{ isAssisting ? "生成建议中…" : "生成 AI 建议" }}
      </Button>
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
          <span class="font-medium text-foreground">推荐标签（点击采用）</span>
          <Button
            type="button"
            size="sm"
            variant="ghost"
            class="h-7 px-2 text-xs"
            @click="emit('adopt-all-tags', result.suggestedTags)"
          >
            全部采用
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
            {{ isTagAdopted(tag) ? `已采用 #${tag}` : `+ #${tag}` }}
          </button>
        </div>
      </div>

      <div
        v-if="result.polishedContent"
        class="flex flex-col gap-1.5 border-t border-border/60 pt-2.5"
      >
        <div class="flex items-center justify-between gap-2">
          <span class="font-medium text-foreground">润色正文候选</span>
          <Button
            type="button"
            size="sm"
            variant="ghost"
            class="h-7 px-2 text-xs"
            @click="emit('adopt-polish', result.polishedContent)"
          >
            采用润色正文
          </Button>
        </div>
        <p class="whitespace-pre-line leading-relaxed text-muted-foreground">
          {{ result.polishedContent }}
        </p>
      </div>

      <div v-if="result.summary" class="flex flex-col gap-1.5 border-t border-border/60 pt-2.5">
        <div class="flex items-center justify-between gap-2">
          <span class="font-medium text-foreground">一句话摘要候选</span>
          <Button
            type="button"
            size="sm"
            variant="ghost"
            class="h-7 px-2 text-xs"
            @click="emit('adopt-summary', result.summary)"
          >
            采用摘要到正文
          </Button>
        </div>
        <p class="leading-relaxed text-muted-foreground">{{ result.summary }}</p>
      </div>
    </div>
  </section>
</template>
