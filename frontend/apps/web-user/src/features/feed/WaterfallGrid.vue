<script setup lang="ts">
import { SearchX } from "@lucide/vue";
import { Button, Skeleton } from "@landfall/ui";
import { onBeforeUnmount, onMounted, ref } from "vue";
import type { PostCardItem } from "./models";
import PostCard from "./PostCard.vue";

const props = withDefaults(
  defineProps<{
    posts: PostCardItem[];
    /** 首屏加载中：展示骨架屏 */
    isLoading?: boolean;
    /** 首屏加载失败：展示错误态与重试入口 */
    isError?: boolean;
    /** 是否还有下一页 */
    hasMore?: boolean;
    /** 正在加载下一页（首屏之后的追加） */
    isFetchingMore?: boolean;
    emptyTitle?: string;
  }>(),
  {
    isLoading: false,
    isError: false,
    hasMore: false,
    isFetchingMore: false,
    emptyTitle: "还没有作品",
  },
);

const emit = defineEmits<{
  select: [postId: string];
  author: [authorId: string];
  retry: [];
  loadMore: [];
}>();

const sentinel = ref<HTMLElement | null>(null);
let observer: IntersectionObserver | null = null;

onMounted(() => {
  if (typeof IntersectionObserver === "undefined" || !sentinel.value) return;
  observer = new IntersectionObserver(
    (entries) => {
      const visible = entries.some((entry) => entry.isIntersecting);
      if (visible && props.hasMore && !props.isLoading && !props.isFetchingMore) {
        emit("loadMore");
      }
    },
    { rootMargin: "200px 0px" },
  );
  observer.observe(sentinel.value);
});

onBeforeUnmount(() => {
  observer?.disconnect();
  observer = null;
});

const SKELETON_HEIGHTS = ["14rem", "18rem", "12rem", "16rem", "20rem", "13rem"];
</script>

<template>
  <div>
    <!-- 首屏骨架屏：列数与真实网格一致，避免加载完成后布局跳动 -->
    <div
      v-if="isLoading && posts.length === 0"
      class="columns-2 gap-3 sm:columns-3 lg:columns-4 2xl:columns-5"
      data-testid="feed-skeleton"
      aria-hidden="true"
    >
      <div
        v-for="(height, index) in SKELETON_HEIGHTS"
        :key="index"
        class="mb-3 break-inside-avoid rounded-card bg-card p-0 shadow-card"
      >
        <Skeleton class="w-full rounded-card" :style="{ height }" />
      </div>
    </div>

    <!-- 首屏失败：给出可重试的错误态，而不是空白页 -->
    <div
      v-else-if="isError && posts.length === 0"
      class="flex flex-col items-center gap-3 py-16"
      data-testid="feed-error"
      role="alert"
    >
      <SearchX class="size-8 text-muted-foreground" aria-hidden="true" />
      <p class="text-sm text-muted-foreground">内容加载失败，请检查网络后重试</p>
      <Button type="button" variant="outline" @click="emit('retry')">重新加载</Button>
    </div>

    <!-- 空态：区分「真的没有内容」与「加载失败」 -->
    <div
      v-else-if="posts.length === 0"
      class="flex flex-col items-center gap-2 py-16"
      data-testid="feed-empty"
      role="status"
    >
      <p class="text-sm font-medium text-foreground">{{ emptyTitle }}</p>
      <p class="text-xs text-muted-foreground">换个筛选条件，或者去发布第一篇作品</p>
    </div>

    <template v-else>
      <div class="columns-2 gap-3 sm:columns-3 lg:columns-4 2xl:columns-5" data-testid="feed-grid">
        <PostCard
          v-for="post in posts"
          :key="post.postId"
          :post="post"
          class="mb-3 break-inside-avoid"
          @select="emit('select', $event)"
          @author="emit('author', $event)"
        />
      </div>

      <div
        ref="sentinel"
        class="flex items-center justify-center py-6 text-xs text-muted-foreground"
      >
        <span v-if="isFetchingMore">加载中…</span>
        <span v-else-if="hasMore">上滑加载更多</span>
        <span v-else>没有更多了</span>
      </div>
    </template>
  </div>
</template>
