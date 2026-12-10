<script setup lang="ts">
import { isApiError } from "@landfall/shared";
import { computed, ref } from "vue";
import { useAuthSessionStore } from "@/stores/auth-session";
import { useRateMutation, useRatingStateQuery } from "./queries";

const props = defineProps<{
  postId: string;
  /** 详情接口带来的均分/人数：演示模式或接口未返回时作为兜底展示。 */
  postRatingAvg?: number;
  postRatingCount?: number;
}>();

const authSession = useAuthSessionStore();
const stateQuery = useRatingStateQuery(() => props.postId);
const rateMutation = useRateMutation(() => props.postId);
const errorMessage = ref<string | null>(null);

const avg = computed(() => stateQuery.data.value?.avg ?? props.postRatingAvg ?? 0);
const count = computed(() => stateQuery.data.value?.count ?? props.postRatingCount ?? 0);
const myScore = computed(() => stateQuery.data.value?.myScore ?? null);

async function chooseScore(score: number): Promise<void> {
  errorMessage.value = null;
  if (!authSession.token) {
    authSession.openAuthDialog("login", "登录后即可评分");
    return;
  }
  try {
    await rateMutation.mutateAsync(score);
  } catch (error) {
    if (isApiError(error) && (error.code === 20001 || error.code === 20006)) {
      authSession.openAuthDialog("login", error.message);
      return;
    }
    errorMessage.value = isApiError(error) ? error.message : "评分失败，请稍后重试";
  }
}
</script>

<template>
  <div class="flex flex-wrap items-center gap-2" data-testid="rating-box">
    <span class="text-xs text-muted-foreground">我的评分</span>
    <button
      v-for="score in 5"
      :key="score"
      type="button"
      class="text-lg leading-none text-amber-500 disabled:opacity-60"
      :aria-label="`打 ${score} 星`"
      :aria-pressed="myScore === score"
      :disabled="rateMutation.isPending.value"
      @click="chooseScore(score)"
    >
      <span aria-hidden="true">{{ myScore !== null && score <= myScore ? "★" : "☆" }}</span>
    </button>
    <span class="text-xs text-muted-foreground"> {{ avg.toFixed(1) }} 分（{{ count }} 人评） </span>
    <span v-if="myScore !== null" class="text-xs text-brand">已评 {{ myScore }} 星</span>
    <p v-if="errorMessage" role="alert" class="text-xs text-destructive">{{ errorMessage }}</p>
  </div>
</template>
