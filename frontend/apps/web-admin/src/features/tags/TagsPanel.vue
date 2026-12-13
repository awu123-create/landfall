<script setup lang="ts">
import type { ListTagsParams, TagSummary } from "@landfall/shared";
import {
  Badge,
  Button,
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
  Input,
  Label,
  Skeleton,
} from "@landfall/ui";
import { RefreshCw, Search, Tags, Trash2 } from "@lucide/vue";
import { computed, ref, watch } from "vue";
import { useRoute, useRouter, type LocationQuery, type LocationQueryRaw } from "vue-router";
import { describeAdminApiError } from "@/lib/admin-api-error";
import { useAdminTagsQuery, useDeleteAdminTagMutation } from "./queries";

const PAGE_SIZE = 10;

const route = useRoute();
const router = useRouter();

function readQuery(value: LocationQuery[string]): string {
  return Array.isArray(value) ? (value[0] ?? "") : (value ?? "");
}

const filters = computed(() => {
  const parsedPage = Number(readQuery(route.query.page));
  return {
    keyword: readQuery(route.query.keyword).trim(),
    page: Number.isInteger(parsedPage) && parsedPage >= 1 ? parsedPage : 1,
  };
});
const keywordDraft = ref(filters.value.keyword);
watch(
  () => filters.value.keyword,
  (keyword) => {
    keywordDraft.value = keyword;
  },
);

function applyFilters(patch: Partial<typeof filters.value>): void {
  const next = { ...filters.value, ...patch };
  const query: LocationQueryRaw = {};
  if (next.keyword) {
    query.keyword = next.keyword;
  }
  if (next.page > 1) {
    query.page = String(next.page);
  }
  void router.replace({ query });
}

const params = computed<ListTagsParams>(() => ({
  keyword: filters.value.keyword || undefined,
  page: filters.value.page,
  pageSize: PAGE_SIZE,
}));

const tagsQuery = useAdminTagsQuery(params);
const deleteMutation = useDeleteAdminTagMutation();

const pageData = computed(() => tagsQuery.data.value ?? null);
const totalPages = computed(() => {
  if (!pageData.value || pageData.value.total === 0) {
    return 1;
  }
  return Math.max(1, Math.ceil(pageData.value.total / (pageData.value.pageSize || PAGE_SIZE)));
});
const listError = computed(() =>
  tagsQuery.isError.value ? describeAdminApiError(tagsQuery.error.value) : null,
);
const modalError = ref<string | null>(null);
const deleteConfirmation = ref<{ open: boolean; tag: TagSummary | null }>({
  open: false,
  tag: null,
});

function applyKeyword(): void {
  applyFilters({ keyword: keywordDraft.value.trim(), page: 1 });
}

function resetFilters(): void {
  keywordDraft.value = "";
  applyFilters({ keyword: "", page: 1 });
}

function goToPage(next: number): void {
  applyFilters({ page: Math.min(Math.max(1, next), totalPages.value) });
}

watch(
  () =>
    [
      pageData.value,
      tagsQuery.isFetching.value,
      tagsQuery.isPlaceholderData.value,
      filters.value.page,
    ] as const,
  ([data, isFetching, isPlaceholderData, page]) => {
    if (data && !isFetching && !isPlaceholderData && page > totalPages.value) {
      applyFilters({ page: totalPages.value });
    }
  },
  { immediate: true },
);

function askDelete(tag: TagSummary): void {
  modalError.value = null;
  deleteConfirmation.value = { open: true, tag };
}

function setDeleteDialogOpen(open: boolean): void {
  if (open) {
    deleteConfirmation.value = { ...deleteConfirmation.value, open: true };
    return;
  }
  deleteConfirmation.value = { open: false, tag: null };
  modalError.value = null;
}

async function confirmDelete(): Promise<void> {
  const tag = deleteConfirmation.value.tag;
  if (!tag) {
    return;
  }
  modalError.value = null;
  try {
    await deleteMutation.mutateAsync(tag.tagId ?? "");
    deleteConfirmation.value = { open: false, tag: null };
  } catch (error) {
    modalError.value = describeAdminApiError(error).detail;
  }
}

function formatTime(iso?: string): string {
  return iso ? new Date(iso).toLocaleString("zh-CN", { hour12: false }) : "—";
}
</script>

<template>
  <section class="space-y-6" aria-label="后台标签管理">
    <header class="flex flex-col gap-3 sm:flex-row sm:items-center sm:justify-between">
      <div class="space-y-1">
        <div class="flex flex-wrap items-center gap-2">
          <h1 class="text-2xl font-semibold tracking-tight text-foreground">标签管理</h1>
          <Badge variant="outline">仅统计非私密作品</Badge>
        </div>
        <p class="text-sm text-muted-foreground">
          删除违规标签会解除作品关联，不影响作品原文与私密作品标签。
        </p>
      </div>
      <Button
        type="button"
        variant="outline"
        aria-label="刷新标签列表"
        :disabled="tagsQuery.isFetching.value"
        @click="tagsQuery.refetch()"
      >
        <RefreshCw
          class="size-4"
          :class="{ 'animate-spin': tagsQuery.isFetching.value }"
          aria-hidden="true"
        />
        刷新
      </Button>
    </header>

    <Card>
      <CardHeader class="space-y-4">
        <div class="flex flex-wrap items-center justify-between gap-2">
          <div>
            <CardTitle class="text-base">标签列表</CardTitle>
            <CardDescription>按引用作品数倒序排列</CardDescription>
          </div>
          <Badge v-if="pageData" variant="secondary">共 {{ pageData.total }} 个标签</Badge>
        </div>
        <form class="flex flex-wrap items-end gap-3" @submit.prevent="applyKeyword">
          <div class="min-w-52 flex-1 space-y-1">
            <Label for="tags-filter-keyword">关键词</Label>
            <Input
              id="tags-filter-keyword"
              v-model="keywordDraft"
              placeholder="搜索标签名"
              autocomplete="off"
            />
          </div>
          <div class="flex items-center gap-2">
            <Button type="submit" variant="secondary">
              <Search class="size-4" aria-hidden="true" />
              搜索
            </Button>
            <Button type="button" variant="ghost" @click="resetFilters">重置</Button>
          </div>
        </form>
      </CardHeader>

      <CardContent class="space-y-4">
        <div v-if="tagsQuery.isPending.value" class="space-y-2" aria-label="标签列表加载中">
          <Skeleton v-for="index in 5" :key="index" class="h-9 w-full" />
        </div>

        <div
          v-else-if="listError"
          role="alert"
          class="space-y-2 rounded-lg border border-destructive/30 bg-destructive/5 p-4 text-sm"
        >
          <p class="font-medium text-destructive">{{ listError.title }}</p>
          <p class="text-muted-foreground">{{ listError.detail }}</p>
          <Button type="button" variant="outline" size="sm" @click="tagsQuery.refetch()">
            重新加载
          </Button>
        </div>

        <div
          v-else-if="pageData && pageData.items.length === 0"
          class="rounded-lg border border-dashed border-border py-10 text-center text-sm text-muted-foreground"
        >
          当前条件下没有标签。
        </div>

        <template v-else-if="pageData">
          <div class="overflow-x-auto rounded-lg border border-border">
            <table class="w-full text-left text-sm" aria-label="后台标签列表">
              <thead class="bg-muted/50 text-xs text-muted-foreground">
                <tr>
                  <th scope="col" class="px-4 py-2.5 font-medium">标签</th>
                  <th scope="col" class="px-4 py-2.5 font-medium">关联作品</th>
                  <th scope="col" class="px-4 py-2.5 font-medium">创建时间</th>
                  <th scope="col" class="px-4 py-2.5 text-right font-medium">操作</th>
                </tr>
              </thead>
              <tbody class="divide-y divide-border">
                <tr v-for="tag in pageData.items" :key="tag.tagId">
                  <td class="px-4 py-2.5">
                    <span
                      class="inline-flex items-center gap-1.5 rounded-full border border-border px-2.5 py-0.5 text-xs text-foreground"
                    >
                      <Tags class="size-3" aria-hidden="true" /># {{ tag.name }}
                    </span>
                  </td>
                  <td class="px-4 py-2.5 text-xs text-muted-foreground tabular-nums">
                    {{ tag.postCount ?? 0 }} 篇
                  </td>
                  <td class="px-4 py-2.5 text-xs text-muted-foreground tabular-nums">
                    {{ formatTime(tag.createdAt) }}
                  </td>
                  <td class="px-4 py-2.5 text-right">
                    <div class="inline-flex items-center gap-1.5">
                      <Button
                        type="button"
                        variant="ghost"
                        size="sm"
                        class="text-destructive hover:text-destructive"
                        :aria-label="`删除标签 ${tag.name}`"
                        @click="askDelete(tag)"
                      >
                        <Trash2 class="size-3.5" aria-hidden="true" />
                        删除
                      </Button>
                    </div>
                  </td>
                </tr>
              </tbody>
            </table>
          </div>

          <div
            class="flex flex-wrap items-center justify-between gap-2 text-xs text-muted-foreground"
          >
            <span
              >第 {{ pageData.page }} / {{ totalPages }} 页，共 {{ pageData.total }} 个标签</span
            >
            <div class="flex items-center gap-2">
              <Button
                type="button"
                variant="outline"
                size="sm"
                :disabled="pageData.page <= 1"
                @click="goToPage(pageData.page - 1)"
              >
                上一页
              </Button>
              <Button
                type="button"
                variant="outline"
                size="sm"
                :disabled="!pageData.hasMore"
                @click="goToPage(pageData.page + 1)"
              >
                下一页
              </Button>
            </div>
          </div>
        </template>
      </CardContent>
    </Card>

    <Dialog :open="deleteConfirmation.open" @update:open="setDeleteDialogOpen">
      <DialogContent class="max-w-md">
        <DialogHeader>
          <DialogTitle>删除标签</DialogTitle>
          <DialogDescription>
            删除「{{ deleteConfirmation.tag?.name }}」后，{{
              deleteConfirmation.tag?.postCount ?? 0
            }}
            篇作品的该标签关联会被解除，作品内容不受影响。
          </DialogDescription>
        </DialogHeader>
        <div
          v-if="modalError"
          role="alert"
          class="rounded-md border border-destructive/30 bg-destructive/5 px-3 py-2 text-sm text-destructive"
        >
          {{ modalError }}
        </div>
        <DialogFooter>
          <Button type="button" variant="outline" @click="setDeleteDialogOpen(false)">
            取消
          </Button>
          <Button
            type="button"
            variant="destructive"
            :disabled="deleteMutation.isPending.value"
            @click="confirmDelete"
            >确认删除</Button
          >
        </DialogFooter>
      </DialogContent>
    </Dialog>
  </section>
</template>
