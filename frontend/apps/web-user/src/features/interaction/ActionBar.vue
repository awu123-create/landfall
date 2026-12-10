<script setup lang="ts">
import { Button } from "@landfall/ui";
import { computed } from "vue";
import { useInteractionStateQuery } from "./queries";
import { useInteractionAction } from "./use-interaction-action";

const props = defineProps<{
  postId: string;
  /** 详情页作品统计里的点赞数：仅在演示模式下作为初始计数。 */
  postLikeCount?: number;
  /** 详情页作品统计里的收藏数：仅在演示模式下作为初始计数。 */
  postCollectCount?: number;
}>();

const seed = computed(() => ({
  likeCount: props.postLikeCount,
  collectCount: props.postCollectCount,
}));

const stateQuery = useInteractionStateQuery(
  () => props.postId,
  () => seed.value,
);
const action = useInteractionAction(
  () => props.postId,
  () => seed.value,
);

const isLiked = computed(() => stateQuery.data.value?.liked ?? false);
const likeCount = computed(() => stateQuery.data.value?.likeCount ?? 0);
const isCollected = computed(() => stateQuery.data.value?.collected ?? false);
const collectCount = computed(() => stateQuery.data.value?.collectCount ?? 0);

function handleLikeClick(): void {
  void action.toggleLike(isLiked.value);
}

function handleCollectClick(): void {
  void action.toggleCollect(isCollected.value);
}
</script>

<template>
  <div class="flex flex-wrap items-center gap-2">
    <Button
      type="button"
      size="sm"
      :variant="isLiked ? 'secondary' : 'ghost'"
      :aria-pressed="isLiked"
      :aria-label="isLiked ? '取消点赞' : '点赞'"
      :disabled="action.isPending.value"
      @click="handleLikeClick"
    >
      <span aria-hidden="true">♥</span>
      <span class="ml-1 tabular-nums">{{ likeCount }}</span>
    </Button>

    <Button
      type="button"
      size="sm"
      :variant="isCollected ? 'secondary' : 'ghost'"
      :aria-pressed="isCollected"
      :aria-label="isCollected ? '取消收藏' : '收藏'"
      :disabled="action.isPending.value"
      @click="handleCollectClick"
    >
      <span aria-hidden="true">☆</span>
      <span class="ml-1 tabular-nums">{{ collectCount }}</span>
    </Button>

    <p v-if="action.errorMessage.value" role="alert" class="text-xs text-destructive">
      {{ action.errorMessage.value }}
    </p>
  </div>
</template>
