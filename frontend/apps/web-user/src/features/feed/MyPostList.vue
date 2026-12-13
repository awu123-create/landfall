<script setup lang="ts">
import { Pencil, Trash2 } from "@lucide/vue";
import { Button, Skeleton } from "@landfall/ui";
import { computed } from "vue";
import { RouterLink } from "vue-router";
import type { MyPostItem, PostStatus, PostVisibility } from "./models";

const props = withDefaults(
  defineProps<{
    posts: MyPostItem[];
    isLoading?: boolean;
    isError?: boolean;
    hasMore?: boolean;
    isFetchingMore?: boolean;
    isLoadMoreError?: boolean;
  }>(),
  {
    isLoading: false,
    isError: false,
    hasMore: false,
    isFetchingMore: false,
    isLoadMoreError: false,
  },
);

const emit = defineEmits<{
  select: [postId: string];
  retry: [];
  edit: [postId: string];
  delete: [postId: string];
  loadMore: [];
}>();

const STATUS_LABEL: Record<PostStatus, string> = {
  PUBLISHED: "已发布",
  TAKEDOWN: "已下架",
  DELETED: "已删除",
};

const VISIBILITY_LABEL: Record<PostVisibility, string> = {
  PUBLIC: "公开",
  FRIENDS: "仅好友可见",
  PRIVATE: "仅自己可见",
};

const rows = computed(() => props.posts);

function statusClass(status: PostStatus): string {
  return status === "TAKEDOWN"
    ? "bg-destructive/10 text-destructive"
    : "bg-muted text-muted-foreground";
}

function formatDate(iso: string): string {
  return iso.slice(0, 10);
}

function loadMore(): void {
  if (props.hasMore && !props.isFetchingMore) {
    emit("loadMore");
  }
}
</script>

<template>
  <div>
    <div v-if="isLoading" class="space-y-2" data-testid="my-posts-skeleton" aria-hidden="true">
      <Skeleton v-for="index in 3" :key="index" class="h-20 w-full rounded-card" />
    </div>

    <div
      v-else-if="isError && rows.length === 0"
      class="flex flex-col items-center gap-3 rounded-card bg-card py-16 shadow-card"
      data-testid="my-posts-error"
      role="alert"
    >
      <p class="text-sm text-muted-foreground">作品加载失败，请检查网络后重试</p>
      <Button type="button" variant="outline" @click="emit('retry')">重新加载</Button>
    </div>

    <div
      v-else-if="rows.length === 0"
      class="flex flex-col items-center gap-3 rounded-card bg-card py-16 shadow-card"
      data-testid="my-posts-empty"
      role="status"
    >
      <p class="text-sm font-medium text-foreground">你还没有发布作品</p>
      <Button as-child type="button" variant="outline">
        <RouterLink to="/publish">去发布作品</RouterLink>
      </Button>
    </div>

    <ul v-else class="flex flex-col gap-2" data-testid="my-posts-list">
      <li
        v-for="post in rows"
        :key="post.postId"
        class="flex items-center gap-3 rounded-card bg-card p-3 shadow-card"
      >
        <button
          type="button"
          class="size-16 shrink-0 overflow-hidden rounded-lg bg-muted focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring"
          :aria-label="`打开作品：${post.title}`"
          @click="emit('select', post.postId)"
        >
          <img
            v-if="post.coverUrl"
            :src="post.coverUrl"
            :alt="`${post.title} 的封面`"
            class="size-full object-cover"
            loading="lazy"
            decoding="async"
          />
        </button>

        <div class="min-w-0 flex-1">
          <p class="line-clamp-1 text-[13px] font-medium text-foreground">{{ post.title }}</p>
          <div class="mt-1.5 flex flex-wrap items-center gap-2 text-[11.5px] text-muted-foreground">
            <span>{{ formatDate(post.createdAt) }}</span>
            <span class="rounded-full px-2 py-0.5" :class="statusClass(post.status)">
              {{ STATUS_LABEL[post.status] }}
            </span>
            <span>{{ VISIBILITY_LABEL[post.visibility] }}</span>
            <span>♥ {{ post.stats.likeCount }}</span>
          </div>
        </div>

        <div class="flex shrink-0 gap-2">
          <Button
            type="button"
            variant="outline"
            size="sm"
            :disabled="post.status === 'DELETED'"
            :aria-label="`编辑作品：${post.title}`"
            @click="emit('edit', post.postId)"
          >
            <Pencil class="size-3.5" aria-hidden="true" />
            编辑
          </Button>
          <Button
            type="button"
            variant="outline"
            size="sm"
            :disabled="post.status === 'DELETED'"
            :aria-label="`删除作品：${post.title}`"
            @click="emit('delete', post.postId)"
          >
            <Trash2 class="size-3.5" aria-hidden="true" />
            删除
          </Button>
        </div>
      </li>
    </ul>

    <div v-if="rows.length > 0" class="flex justify-center py-6 text-xs text-muted-foreground">
      <span v-if="isFetchingMore">加载中…</span>
      <div
        v-else-if="isLoadMoreError && hasMore"
        class="flex flex-col items-center gap-2"
        role="alert"
      >
        <p>加载更多失败</p>
        <Button type="button" variant="outline" size="sm" @click="loadMore">重试加载更多</Button>
      </div>
      <Button v-else-if="hasMore" type="button" variant="outline" size="sm" @click="loadMore">
        加载更多
      </Button>
      <span v-else>没有更多了</span>
    </div>
  </div>
</template>
