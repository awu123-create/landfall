<script setup lang="ts">
import { Input } from "@landfall/ui";
import { Search } from "@lucide/vue";
import { computed, ref } from "vue";
import { useRoute, useRouter } from "vue-router";
import {
  WaterfallGrid,
  flattenPostPages,
  useDiscoverQuery,
  useOpenAuthorProfile,
  type PostCardItem,
  type PostSortKey,
} from "@/features/feed";
import { AppShell } from "@/layouts";

const SORT_OPTIONS: { key: PostSortKey; label: string }[] = [
  { key: "RECOMMEND", label: "推荐" },
  { key: "LATEST", label: "最新" },
  { key: "HOT", label: "最热" },
  { key: "TOP_RATED", label: "最高分" },
];

const route = useRoute();
const router = useRouter();
const openAuthorProfile = useOpenAuthorProfile();

/** 排序档位来自 URL，刷新与分享链接都能还原。 */
const sort = computed<PostSortKey>(() => {
  const raw = String(route.query.sort ?? "RECOMMEND");
  return SORT_OPTIONS.some((option) => option.key === raw) ? (raw as PostSortKey) : "RECOMMEND";
});

const feedQuery = useDiscoverQuery(sort);
/** 多页结果摊平成一张列表，交给瀑布流做触底加载。 */
const posts = computed<PostCardItem[]>(() => flattenPostPages(feedQuery.data.value?.pages ?? []));
const hasMore = computed(() => Boolean(feedQuery.hasNextPage.value));

function loadMore(): void {
  if (feedQuery.hasNextPage.value && !feedQuery.isFetchingNextPage.value) {
    void feedQuery.fetchNextPage();
  }
}

function changeSort(key: PostSortKey): void {
  if (key === sort.value) return;
  void router.replace({ name: "discover", query: key === "RECOMMEND" ? {} : { sort: key } });
}

const quickKeyword = ref("");

function submitQuickSearch(): void {
  const keyword = quickKeyword.value.trim();
  void router.push({ name: "search", query: keyword ? { keyword } : {} });
}

function openPost(postId: string): void {
  void router.push({ name: "post-detail", params: { postId } });
}
</script>

<template>
  <AppShell>
    <template #header-left>
      <h1 class="text-base font-semibold text-foreground">发现</h1>

      <div class="flex flex-wrap items-center gap-0.5" role="tablist" aria-label="排序档位">
        <button
          v-for="option in SORT_OPTIONS"
          :key="option.key"
          type="button"
          role="tab"
          :aria-selected="sort === option.key"
          class="rounded-full px-3 py-1.5 text-sm text-muted-foreground transition-colors hover:bg-muted hover:text-foreground aria-[selected=true]:bg-muted aria-[selected=true]:font-semibold aria-[selected=true]:text-foreground"
          @click="changeSort(option.key)"
        >
          {{ option.label }}
        </button>
      </div>

      <form
        class="min-w-36 flex-1 sm:max-w-xs lg:ml-2"
        role="search"
        aria-label="发现页快捷搜索"
        @submit.prevent="submitQuickSearch"
      >
        <div class="relative">
          <Search
            class="pointer-events-none absolute left-3 top-1/2 size-4 -translate-y-1/2 text-muted-foreground"
            aria-hidden="true"
          />
          <Input
            v-model="quickKeyword"
            type="search"
            aria-label="快捷搜索关键词"
            placeholder="搜索作品"
            autocomplete="off"
            class="h-9 rounded-full bg-muted/60 pl-9 text-sm focus-visible:bg-background"
          />
        </div>
      </form>
    </template>

    <div class="mx-auto max-w-[1600px] px-3 py-4 lg:px-6 lg:py-5">
      <WaterfallGrid
        :posts="posts"
        :is-loading="feedQuery.isPending.value"
        :is-error="feedQuery.isError.value"
        :has-more="hasMore"
        :is-fetching-more="feedQuery.isFetchingNextPage.value"
        :is-load-more-error="feedQuery.isFetchNextPageError.value"
        empty-title="还没有作品"
        @select="openPost"
        @author="openAuthorProfile"
        @load-more="loadMore"
        @retry="feedQuery.refetch()"
      />
    </div>
  </AppShell>
</template>
