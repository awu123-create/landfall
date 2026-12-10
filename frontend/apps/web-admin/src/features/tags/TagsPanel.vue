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
import { Pencil, RefreshCw, Search, Tags, Trash2 } from "@lucide/vue";
import { computed, ref } from "vue";
import { describeAdminApiError } from "@/lib/admin-api-error";
import { useAdminTagsQuery, useDeleteAdminTagMutation, useRenameTagMutation } from "./queries";

const PAGE_SIZE = 10;

const keywordDraft = ref("");
const keyword = ref("");
const page = ref(1);
const params = computed<ListTagsParams>(() => ({
  keyword: keyword.value || undefined,
  page: page.value,
  pageSize: PAGE_SIZE,
}));

const tagsQuery = useAdminTagsQuery(params);
const renameMutation = useRenameTagMutation();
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
const actionError = ref<string | null>(null);

const renameDialog = ref<{ open: boolean; tag: TagSummary | null; name: string }>({
  open: false,
  tag: null,
  name: "",
});
const deleteConfirmation = ref<{ open: boolean; tag: TagSummary | null }>({
  open: false,
  tag: null,
});

function applyKeyword(): void {
  keyword.value = keywordDraft.value.trim();
  page.value = 1;
}

function resetFilters(): void {
  keywordDraft.value = "";
  keyword.value = "";
  page.value = 1;
}

function goToPage(next: number): void {
  page.value = Math.min(Math.max(1, next), totalPages.value);
}

function openRename(tag: TagSummary): void {
  renameDialog.value = { open: true, tag, name: tag.name ?? "" };
}

async function submitRename(): Promise<void> {
  const tag = renameDialog.value.tag;
  const name = renameDialog.value.name.trim();
  if (!tag || !name) {
    return;
  }
  actionError.value = null;
  try {
    await renameMutation.mutateAsync({ tagId: tag.tagId ?? "", name });
    renameDialog.value = { open: false, tag: null, name: "" };
  } catch (error) {
    actionError.value = describeAdminApiError(error).detail;
  }
}

async function confirmDelete(): Promise<void> {
  const tag = deleteConfirmation.value.tag;
  if (!tag) {
    return;
  }
  actionError.value = null;
  try {
    await deleteMutation.mutateAsync(tag.tagId ?? "");
  } catch (error) {
    actionError.value = describeAdminApiError(error).detail;
  } finally {
    deleteConfirmation.value = { open: false, tag: null };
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
          <Badge variant="outline">改名自动归一化</Badge>
        </div>
        <p class="text-sm text-muted-foreground">
          标签名统一去空白、去前导 # 并转小写；删除标签只解除作品关联，不影响作品本身。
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
        <div
          v-if="actionError"
          role="alert"
          class="rounded-md border border-destructive/30 bg-destructive/5 px-3 py-2 text-xs text-destructive"
        >
          {{ actionError }}
        </div>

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
                        :aria-label="`重命名标签 ${tag.name}`"
                        @click="openRename(tag)"
                      >
                        <Pencil class="size-3.5" aria-hidden="true" />
                        改名
                      </Button>
                      <Button
                        type="button"
                        variant="ghost"
                        size="sm"
                        class="text-destructive hover:text-destructive"
                        :aria-label="`删除标签 ${tag.name}`"
                        @click="deleteConfirmation = { open: true, tag }"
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

    <Dialog
      :open="renameDialog.open"
      @update:open="(open: boolean) => (renameDialog = { ...renameDialog, open })"
    >
      <DialogContent class="max-w-md">
        <DialogHeader>
          <DialogTitle>重命名标签</DialogTitle>
          <DialogDescription>
            保存后统一归一化（去首尾空白、去前导 #、转小写），重名会被服务端拒绝。
          </DialogDescription>
        </DialogHeader>
        <div class="space-y-1.5">
          <Label for="tag-rename-input">标签名</Label>
          <Input id="tag-rename-input" v-model="renameDialog.name" />
        </div>
        <DialogFooter>
          <Button
            type="button"
            variant="outline"
            @click="renameDialog = { open: false, tag: null, name: '' }"
            >取消</Button
          >
          <Button type="button" :disabled="renameMutation.isPending.value" @click="submitRename"
            >保存</Button
          >
        </DialogFooter>
      </DialogContent>
    </Dialog>

    <Dialog
      :open="deleteConfirmation.open"
      @update:open="(open: boolean) => (deleteConfirmation = { ...deleteConfirmation, open })"
    >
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
        <DialogFooter>
          <Button
            type="button"
            variant="outline"
            @click="deleteConfirmation = { open: false, tag: null }"
            >取消</Button
          >
          <Button type="button" variant="destructive" @click="confirmDelete">确认删除</Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  </section>
</template>
