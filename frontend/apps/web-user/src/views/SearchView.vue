<script setup lang="ts">
import { Search } from "@lucide/vue";
import { Button, Input } from "@landfall/ui";
import { computed, ref, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import {
  WaterfallGrid,
  flattenPostPages,
  parseSearchCriteria,
  useHotTagsQuery,
  useOpenAuthorProfile,
  useSearchQuery,
  type PostCardItem,
} from "@/features/feed";
import { AppShell } from "@/layouts";

const route = useRoute();
const router = useRouter();
const openAuthorProfile = useOpenAuthorProfile();
const parsedCriteria = computed(() => parseSearchCriteria(route.query));

const keyword = ref(parsedCriteria.value.criteria.keyword ?? "");
const contentType = ref(parsedCriteria.value.criteria.contentType ?? "");
const sort = ref(parsedCriteria.value.criteria.sort ?? "LATEST");
const from = ref(parsedCriteria.value.criteria.from ?? "");
const to = ref(parsedCriteria.value.criteria.to ?? "");
const selectedTagIds = ref<string[]>(parsedCriteria.value.criteria.tagIds ?? []);
/** 与 selectedTagIds 对齐的标签名，仅用于展示胶囊；来源是 URL 的 tagNames 或热门标签点选。 */
const selectedTagNames = ref<string[]>(parsedCriteria.value.tagNames);

const UUID_SHORT_ID_PATTERN = /^[0-9a-f-]+$/i;

/** 已选标签展示名：有名字用名字，缺失或数量不匹配时回退为短 ID。 */
function tagDisplayName(index: number): string {
  const name = selectedTagNames.value[index];
  if (name) return name;
  const id = selectedTagIds.value[index] ?? "";
  return UUID_SHORT_ID_PATTERN.test(id) ? id.slice(0, 8) : id;
}

/** 按 tagIds 对齐补齐名字数组，避免只给部分标签携带名字时错位。 */
function alignedTagNames(): string[] {
  return selectedTagIds.value.map((_, index) => selectedTagNames.value[index] ?? "");
}

const hotTagsQuery = useHotTagsQuery(50);
const hotTags = computed(() => hotTagsQuery.data.value ?? []);

/** 多选：再次点击已选标签即取消；多个标签之间是「同时包含」的 AND 语义。 */
function toggleTag(tagId: string, tagName: string): void {
  const index = selectedTagIds.value.indexOf(tagId);
  if (index >= 0) {
    removeTag(tagId);
    return;
  }
  selectedTagIds.value = [...selectedTagIds.value, tagId];
  selectedTagNames.value = [...alignedTagNames(), tagName];
  submit();
}

/** 从「当前已选标签」行移除单个标签；不依赖该标签是否仍在公开热门前 50。 */
function removeTag(tagId: string): void {
  const index = selectedTagIds.value.indexOf(tagId);
  if (index < 0) return;
  const names = alignedTagNames();
  selectedTagIds.value = selectedTagIds.value.filter((_, itemIndex) => itemIndex !== index);
  selectedTagNames.value = names.filter((_, itemIndex) => itemIndex !== index);
  submit();
}

/** 一键清空全部筛选（关键词、标签、内容类型、日期、排序）。 */
function clearFilters(): void {
  keyword.value = "";
  contentType.value = "";
  sort.value = "LATEST";
  from.value = "";
  to.value = "";
  selectedTagIds.value = [];
  selectedTagNames.value = [];
  void router.replace({ name: "search" });
}

const hasFilter = computed(() => {
  const criteria = parsedCriteria.value.criteria;
  return Boolean(
    criteria.keyword ||
    criteria.contentType ||
    criteria.from ||
    criteria.to ||
    criteria.tagIds?.length,
  );
});
const hasDateRangeError = computed(() => parsedCriteria.value.hasDateRangeError);
const hasActiveFilter = computed(() => hasFilter.value || sort.value !== "LATEST");
const searchQuery = useSearchQuery(
  () => parsedCriteria.value.criteria,
  () => hasFilter.value && !hasDateRangeError.value,
);
const results = computed<PostCardItem[]>(() =>
  flattenPostPages(searchQuery.data.value?.pages ?? []),
);

watch(parsedCriteria, ({ criteria, tagNames }) => {
  keyword.value = criteria.keyword ?? "";
  contentType.value = criteria.contentType ?? "";
  sort.value = criteria.sort ?? "LATEST";
  from.value = criteria.from ?? "";
  to.value = criteria.to ?? "";
  selectedTagIds.value = criteria.tagIds ?? [];
  selectedTagNames.value = tagNames;
});

function submit(): void {
  void router.replace({
    name: "search",
    query: {
      ...(keyword.value.trim() ? { keyword: keyword.value.trim() } : {}),
      ...(selectedTagIds.value.length > 0 ? { tagIds: selectedTagIds.value } : {}),
      ...(selectedTagIds.value.length > 0 ? { tagNames: alignedTagNames() } : {}),
      ...(contentType.value ? { type: contentType.value } : {}),
      ...(from.value ? { from: from.value } : {}),
      ...(to.value ? { to: to.value } : {}),
      ...(sort.value && sort.value !== "LATEST" ? { sort: sort.value } : {}),
    },
  });
}

function loadMore(): void {
  if (searchQuery.hasNextPage.value && !searchQuery.isFetchingNextPage.value) {
    void searchQuery.fetchNextPage();
  }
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

          <label class="flex items-center gap-2 text-muted-foreground">
            发布日起
            <input
              v-model="from"
              type="date"
              aria-label="发布日起点"
              :max="to || undefined"
              class="rounded-md border border-border bg-background px-2 py-1.5 text-foreground"
              @change="submit"
            />
          </label>

          <label class="flex items-center gap-2 text-muted-foreground">
            至
            <input
              v-model="to"
              type="date"
              aria-label="发布日终点"
              :min="from || undefined"
              class="rounded-md border border-border bg-background px-2 py-1.5 text-foreground"
              @change="submit"
            />
          </label>
        </div>

        <div v-if="hotTags.length > 0" class="flex flex-wrap items-center gap-2 text-sm">
          <span class="text-muted-foreground">热门标签</span>
          <button
            v-for="tag in hotTags"
            :key="tag.tagId"
            type="button"
            :aria-pressed="selectedTagIds.includes(tag.tagId)"
            class="rounded-full border border-border px-2.5 py-1 text-xs text-muted-foreground transition-colors hover:bg-muted aria-[pressed=true]:border-brand aria-[pressed=true]:bg-brand-soft aria-[pressed=true]:font-medium aria-[pressed=true]:text-brand"
            @click="toggleTag(tag.tagId, tag.name)"
          >
            #{{ tag.name }}
            <span class="text-[10px] opacity-70">{{ tag.postCount }}</span>
          </button>
        </div>
      </form>

      <div
        v-if="selectedTagIds.length > 0 || hasActiveFilter"
        class="mb-4 flex flex-wrap items-center gap-2 text-sm"
        data-testid="selected-tags"
      >
        <span v-if="selectedTagIds.length > 0" class="text-muted-foreground">已选标签</span>
        <span
          v-for="(tagId, index) in selectedTagIds"
          :key="tagId"
          class="inline-flex items-center gap-1 rounded-full border border-brand bg-brand-soft px-2.5 py-1 text-xs font-medium text-brand"
        >
          #{{ tagDisplayName(index) }}
          <button
            type="button"
            class="ml-0.5 rounded-full px-0.5 text-brand/70 hover:text-brand"
            :aria-label="`移除标签 ${tagDisplayName(index)}`"
            @click="removeTag(tagId)"
          >
            ×
          </button>
        </span>
        <button
          type="button"
          class="ml-auto rounded-md border border-border px-2.5 py-1 text-xs text-muted-foreground hover:text-foreground"
          data-testid="clear-filters"
          @click="clearFilters"
        >
          清空筛选
        </button>
      </div>

      <p
        v-if="hasFilter && hasDateRangeError"
        class="rounded-card bg-card p-4 text-sm text-destructive shadow-card"
        role="alert"
      >
        起始日期不能晚于结束日期
      </p>

      <div
        v-else-if="!hasFilter"
        class="flex flex-col items-center gap-2 rounded-card bg-card py-16 shadow-card"
        data-testid="search-hint"
        role="status"
      >
        <p class="text-sm font-medium text-foreground">输入关键词、选择标签或内容形态开始检索</p>
        <p class="text-xs text-muted-foreground">多个标签之间是「同时包含」的筛选关系</p>
      </div>

      <WaterfallGrid
        v-else
        :posts="results"
        :is-loading="searchQuery.isPending.value"
        :is-error="searchQuery.isError.value && results.length === 0"
        :has-more="searchQuery.hasNextPage.value"
        :is-fetching-more="searchQuery.isFetchingNextPage.value"
        :is-load-more-error="searchQuery.isFetchNextPageError.value"
        empty-title="没有符合条件的作品"
        @select="openPost"
        @author="openAuthorProfile"
        @load-more="loadMore"
        @retry="searchQuery.refetch()"
      />
    </div>
  </AppShell>
</template>
