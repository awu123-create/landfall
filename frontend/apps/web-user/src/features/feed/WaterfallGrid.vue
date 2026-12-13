<script setup lang="ts">
import { SearchX } from "@lucide/vue";
import { Button, Skeleton } from "@landfall/ui";
import { onBeforeUnmount, ref, watch } from "vue";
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
    /** 下一页加载失败：保留现有列表并提供重试 */
    isLoadMoreError?: boolean;
    emptyTitle?: string;
  }>(),
  {
    isLoading: false,
    isError: false,
    hasMore: false,
    isFetchingMore: false,
    isLoadMoreError: false,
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

function requestLoadMore(): void {
  if (props.hasMore && !props.isLoading && !props.isFetchingMore && !props.isLoadMoreError) {
    emit("loadMore");
  }
}

function retryLoadMore(): void {
  if (props.hasMore && !props.isLoading && !props.isFetchingMore) {
    emit("loadMore");
  }
}

watch(
  [sentinel, () => props.hasMore, () => props.isLoading, () => props.isLoadMoreError],
  () => {
    const element = sentinel.value;
    if (!element || typeof IntersectionObserver === "undefined") {
      observer?.disconnect();
      observer = null;
      return;
    }
    if (!observer) {
      observer = new IntersectionObserver(
        (entries) => {
          if (entries.some((entry) => entry.isIntersecting)) {
            requestLoadMore();
          }
        },
        { rootMargin: "200px 0px" },
      );
      observer.observe(element);
    }
  },
  { immediate: true, flush: "post" },
);

watch(
  () => props.isFetchingMore,
  (isFetching, wasFetching) => {
    const element = sentinel.value;
    if (
      !wasFetching ||
      isFetching ||
      !element ||
      !observer ||
      !props.hasMore ||
      props.isLoading ||
      props.isLoadMoreError
    ) {
      return;
    }
    observer.unobserve(element);
    observer.observe(element);
  },
  { flush: "post" },
);

onBeforeUnmount(() => {
  observer?.disconnect();
  observer = null;
});

const SKELETON_HEIGHTS = ["14rem", "18rem", "12rem", "16rem", "20rem", "13rem"];
</script>

<template>
  <div>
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
        <div
          v-else-if="isLoadMoreError && hasMore"
          class="flex flex-col items-center gap-2"
          role="alert"
        >
          <p>加载更多失败</p>
          <Button type="button" variant="outline" size="sm" @click="retryLoadMore">
            重试加载更多
          </Button>
        </div>
        <Button v-else-if="hasMore" type="button" variant="ghost" size="sm" @click="retryLoadMore">
          加载更多
        </Button>
        <span v-else>没有更多了</span>
      </div>
    </template>
  </div>
</template>
