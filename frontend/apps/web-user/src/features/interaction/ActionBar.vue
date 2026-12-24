<script setup lang="ts">
import { Bookmark, Heart, MessageCircle } from "@lucide/vue";
import { computed } from "vue";
import { useInteractionStateQuery } from "./queries";
import { useInteractionAction } from "./use-interaction-action";

const props = defineProps<{
  postId: string;
  /** 详情页作品统计里的点赞数：仅在演示模式下作为初始计数。 */
  postLikeCount?: number;
  /** 详情页作品统计里的收藏数：仅在演示模式下作为初始计数。 */
  postCollectCount?: number;
  /** 详情页作品统计里的评论数：用于互动条展示与点击聚焦评论框。 */
  postCommentCount?: number;
}>();

const emit = defineEmits<{ comment: [] }>();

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
const commentCount = computed(() => props.postCommentCount ?? 0);

function handleLikeClick(): void {
  void action.toggleLike(isLiked.value);
}

function handleCollectClick(): void {
  void action.toggleCollect(isCollected.value);
}
</script>

<template>
  <div class="flex flex-wrap items-center gap-1 sm:gap-3">
    <button
      type="button"
      class="inline-flex items-center gap-1.5 rounded-full px-2 py-1.5 text-sm text-muted-foreground transition-colors hover:bg-muted hover:text-foreground focus-visible:outline-2 focus-visible:outline-ring"
      aria-label="评论"
      @click="emit('comment')"
    >
      <MessageCircle class="size-5" aria-hidden="true" />
      <span class="tabular-nums">{{ commentCount }}</span>
    </button>

    <button
      type="button"
      class="inline-flex items-center gap-1.5 rounded-full px-2 py-1.5 text-sm transition-colors focus-visible:outline-2 focus-visible:outline-ring disabled:pointer-events-none disabled:opacity-50"
      :class="
        isLiked
          ? 'font-medium text-foreground'
          : 'text-muted-foreground hover:bg-muted hover:text-foreground'
      "
      :aria-pressed="isLiked"
      :aria-label="isLiked ? '取消点赞' : '点赞'"
      :disabled="action.isPending.value"
      @click="handleLikeClick"
    >
      <Heart class="size-5" :class="{ 'fill-current': isLiked }" aria-hidden="true" />
      <span class="tabular-nums">{{ likeCount }}</span>
    </button>

    <button
      type="button"
      class="inline-flex items-center gap-1.5 rounded-full px-2 py-1.5 text-sm transition-colors focus-visible:outline-2 focus-visible:outline-ring disabled:pointer-events-none disabled:opacity-50"
      :class="
        isCollected
          ? 'font-medium text-foreground'
          : 'text-muted-foreground hover:bg-muted hover:text-foreground'
      "
      :aria-pressed="isCollected"
      :aria-label="isCollected ? '取消收藏' : '收藏'"
      :disabled="action.isPending.value"
      @click="handleCollectClick"
    >
      <Bookmark class="size-5" :class="{ 'fill-current': isCollected }" aria-hidden="true" />
      <span class="tabular-nums">{{ collectCount }}</span>
    </button>

    <p v-if="action.errorMessage.value" role="alert" class="w-full text-xs text-destructive">
      {{ action.errorMessage.value }}
    </p>
  </div>
</template>
