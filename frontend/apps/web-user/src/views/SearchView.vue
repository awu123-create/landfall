<script setup lang="ts">
import { Search } from "@lucide/vue";
import { Button, Input } from "@landfall/ui";
import { computed, ref, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import {
  WaterfallGrid,
  useOpenAuthorProfile,
  useSearchQuery,
  type PostCardItem,
  type PostContentType,
  type PostSearchCriteria,
} from "@/features/feed";
import { AppShell } from "@/layouts";

const route = useRoute();
const router = useRouter();
const openAuthorProfile = useOpenAuthorProfile();

const keyword = ref(String(route.query.keyword ?? ""));
const contentType = ref(String(route.query.type ?? ""));
const sort = ref(String(route.query.sort ?? "LATEST"));

const criteria = computed<PostSearchCriteria>(() => ({
  keyword: String(route.query.keyword ?? "") || undefined,
  contentType: (String(route.query.type ?? "") || undefined) as PostContentType | undefined,
  sort: (String(route.query.sort ?? "LATEST") || "LATEST") as PostSearchCriteria["sort"],
}));

/** 契约要求至少一个筛选条件；本页只有关键词与内容形态，故以二者是否填写为准。 */
const hasFilter = computed(() => Boolean(criteria.value.keyword || criteria.value.contentType));

const searchQuery = useSearchQuery(criteria.value, hasFilter.value);
const results = computed<PostCardItem[]>(() => searchQuery.data.value ?? []);

watch(
  () => route.query,
  () => {
    keyword.value = String(route.query.keyword ?? "");
    contentType.value = String(route.query.type ?? "");
    sort.value = String(route.query.sort ?? "LATEST");
  },
);

function submit(): void {
  void router.replace({
    name: "search",
    query: {
      ...(keyword.value.trim() ? { keyword: keyword.value.trim() } : {}),
      ...(contentType.value ? { type: contentType.value } : {}),
      ...(sort.value && sort.value !== "LATEST" ? { sort: sort.value } : {}),
    },
  });
}

function openPost(postId: string): void {
  void router.push({ name: "post-detail", params: { postId } });
}
</script>

<template>
  <AppShell>
    <div class="mx-auto max-w-[1600px] px-3 py-4 lg:px-6 lg:py-6">
      <form
        class="mb-5 flex flex-col gap-3 rounded-card bg-card p-4 shadow-card"
        @submit.prevent="submit"
      >
        <div class="flex flex-wrap items-center gap-2">
          <Input
            v-model="keyword"
            type="search"
            placeholder="搜索标题或正文"
            aria-label="搜索关键词"
            class="min-w-0 flex-1"
          />
          <Button type="submit">
            <Search class="size-4" aria-hidden="true" />
            搜索
          </Button>
        </div>

        <div class="flex flex-wrap items-center gap-3 text-sm">
          <label class="flex items-center gap-2 text-muted-foreground">
            内容形态
            <select
              v-model="contentType"
              class="rounded-md border border-border bg-background px-2 py-1.5 text-foreground"
              @change="submit"
            >
              <option value="">全部</option>
              <option value="TEXT">纯文本</option>
              <option value="IMAGE">图文</option>
              <option value="VIDEO">视频</option>
            </select>
          </label>

          <label class="flex items-center gap-2 text-muted-foreground">
            排序
            <select
              v-model="sort"
              class="rounded-md border border-border bg-background px-2 py-1.5 text-foreground"
              @change="submit"
            >
              <option value="LATEST">最新</option>
              <option value="HOT">最热</option>
              <option value="TOP_RATED">最高分</option>
            </select>
          </label>
        </div>
      </form>

      <div
        v-if="!hasFilter"
        class="flex flex-col items-center gap-2 rounded-card bg-card py-16 shadow-card"
        data-testid="search-hint"
        role="status"
      >
        <p class="text-sm font-medium text-foreground">输入关键词或选择内容形态开始检索</p>
        <p class="text-xs text-muted-foreground">
          日期区间与标签筛选待接入（与 #25 的接口参数一并补齐）
        </p>
      </div>

      <WaterfallGrid
        v-else
        :posts="results"
        :is-loading="searchQuery.isPending.value"
        :is-error="searchQuery.isError.value"
        empty-title="没有符合条件的作品"
        @select="openPost"
        @author="openAuthorProfile"
        @retry="searchQuery.refetch()"
      />
    </div>
  </AppShell>
</template>
