<script setup lang="ts">
import type { CommentAdminSummary } from "@landfall/shared";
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
import { CheckCircle2, RefreshCw, RotateCcw, Search, ShieldBan } from "@lucide/vue";
import { computed, ref, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import { describeAdminApiError } from "@/lib/admin-api-error";
import {
  buildCommentQueryFromFilters,
  isValidCommentPostId,
  parseCommentFiltersFromQuery,
  type CommentFilters,
  type CommentStatusFilter,
} from "./comment-filters";
import {
  useAdminCommentsQuery,
  useRestoreCommentMutation,
  useTakedownCommentMutation,
} from "./queries";

const route = useRoute();
const router = useRouter();
const filters = computed<CommentFilters>(() => parseCommentFiltersFromQuery(route.query));
const keywordDraft = ref(filters.value.keyword);
const postIdDraft = ref(filters.value.postId);

watch(
  () => [filters.value.keyword, filters.value.postId] as const,
  ([keyword, postId]) => {
    keywordDraft.value = keyword;
    postIdDraft.value = postId;
  },
);

const commentsQuery = useAdminCommentsQuery(filters);
const takedownMutation = useTakedownCommentMutation();
const restoreMutation = useRestoreCommentMutation();

const pageData = computed(() => commentsQuery.data.value ?? null);
const totalPages = computed(() => {
  if (!pageData.value || pageData.value.total === 0) {
    return 1;
  }
  return Math.max(
    1,
    Math.ceil(pageData.value.total / (pageData.value.pageSize || filters.value.pageSize)),
  );
});
const listError = computed(() =>
  commentsQuery.isError.value ? describeAdminApiError(commentsQuery.error.value) : null,
);
const isPostIdInvalid = computed(() => !isValidCommentPostId(filters.value.postId));
const actionError = ref<string | null>(null);
const modalError = ref<string | null>(null);
const takedownTarget = ref<CommentAdminSummary | null>(null);

const STATUS_LABELS: Record<string, string> = {
  NORMAL: "正常",
  SHADOW_HIDDEN: "影子隐藏",
  TAKEDOWN: "已下架",
  DELETED: "已删除",
};

function syncDraftsToCommitted(): void {
  keywordDraft.value = filters.value.keyword;
  postIdDraft.value = filters.value.postId;
}

function applyFilters(patch: Partial<CommentFilters>): void {
  // 勾选 / 下拉 / 翻页等即时查询会整体替换筛选条件：未提交的文本草稿若保留，会与已生效条件不一致。
  syncDraftsToCommitted();
  void router.replace({
    query: buildCommentQueryFromFilters({ ...filters.value, ...patch }),
  });
}

function applySearch(): void {
  applyFilters({
    keyword: keywordDraft.value.trim(),
    postId: postIdDraft.value.trim(),
    page: 1,
  });
}

function resetFilters(): void {
  keywordDraft.value = "";
  postIdDraft.value = "";
  applyFilters({ keyword: "", status: "", postId: "", reportedOnly: false, page: 1 });
}

function changeStatus(event: Event): void {
  const status = (event.target as HTMLSelectElement).value as CommentStatusFilter;
  applyFilters({ status, page: 1 });
}

function changeReportedOnly(event: Event): void {
  const reportedOnly = (event.target as HTMLInputElement).checked;
  applyFilters({ reportedOnly, page: 1 });
}

function goToPage(next: number): void {
  applyFilters({ page: Math.min(Math.max(1, next), totalPages.value) });
}

watch(
  () =>
    [
      pageData.value,
      commentsQuery.isFetching.value,
      commentsQuery.isPlaceholderData.value,
      filters.value.page,
    ] as const,
  ([data, isFetching, isPlaceholderData, page]) => {
    if (data && !isFetching && !isPlaceholderData && page > totalPages.value) {
      applyFilters({ page: totalPages.value });
    }
  },
  { immediate: true },
);

function askTakedown(comment: CommentAdminSummary): void {
  modalError.value = null;
  takedownTarget.value = comment;
}

function setTakedownDialogOpen(open: boolean): void {
  if (!open) {
    takedownTarget.value = null;
    modalError.value = null;
  }
}

async function confirmTakedown(): Promise<void> {
  const target = takedownTarget.value;
  if (!target) {
    return;
  }
  modalError.value = null;
  try {
    await takedownMutation.mutateAsync(target.commentId);
    takedownTarget.value = null;
  } catch (error) {
    modalError.value = describeAdminApiError(error).detail;
  }
}

async function restore(comment: CommentAdminSummary): Promise<void> {
  actionError.value = null;
  try {
    await restoreMutation.mutateAsync(comment.commentId);
  } catch (error) {
    actionError.value = describeAdminApiError(error).detail;
  }
}

function formatTime(iso: string): string {
  return new Date(iso).toLocaleString("zh-CN", { hour12: false });
}
</script>

<template>
  <section class="space-y-6" aria-label="后台评论管理">
    <header class="flex flex-col gap-3 sm:flex-row sm:items-center sm:justify-between">
      <div class="space-y-1">
        <div class="flex flex-wrap items-center gap-2">
          <h1 class="text-2xl font-semibold tracking-tight text-foreground">评论管理</h1>
          <Badge variant="outline">覆盖四态治理</Badge>
        </div>
        <p class="text-sm text-muted-foreground">
          复审阿瓦隆影子隐藏评论，下架违规内容或恢复误下架评论；用户自删记录仅保留审计。
        </p>
      </div>
      <Button
        type="button"
        variant="outline"
        aria-label="刷新评论列表"
        :disabled="isPostIdInvalid || commentsQuery.isFetching.value"
        @click="commentsQuery.refetch()"
      >
        <RefreshCw
          class="size-4"
          :class="{ 'animate-spin': commentsQuery.isFetching.value }"
          aria-hidden="true"
        />
        刷新
      </Button>
    </header>

    <Card>
      <CardHeader class="space-y-4">
        <div class="flex flex-wrap items-center justify-between gap-2">
          <div>
            <CardTitle class="text-base">全站评论</CardTitle>
            <CardDescription>按正文关键词、状态、作品 UUID 与是否被举报组合筛选</CardDescription>
          </div>
          <Badge v-if="pageData && !isPostIdInvalid" variant="secondary">
            共 {{ pageData.total }} 条
          </Badge>
        </div>

        <form class="flex flex-wrap items-end gap-3" @submit.prevent="applySearch">
          <div class="min-w-52 flex-1 space-y-1">
            <Label for="comments-filter-keyword">评论关键词</Label>
            <Input
              id="comments-filter-keyword"
              v-model="keywordDraft"
              placeholder="搜索评论正文"
              autocomplete="off"
            />
          </div>
          <div class="min-w-64 flex-1 space-y-1">
            <Label for="comments-filter-post-id">作品 UUID</Label>
            <Input
              id="comments-filter-post-id"
              v-model="postIdDraft"
              placeholder="精确匹配作品 UUID"
              autocomplete="off"
              :aria-invalid="isPostIdInvalid"
              aria-describedby="comments-post-id-error"
            />
          </div>
          <div class="w-44 space-y-1">
            <Label for="comments-filter-status">评论状态</Label>
            <select
              id="comments-filter-status"
              :value="filters.status"
              class="flex h-9 w-full rounded-md border border-input bg-background px-3 py-1 text-sm text-foreground"
              @change="changeStatus"
            >
              <option value="">全部状态</option>
              <option value="NORMAL">正常</option>
              <option value="SHADOW_HIDDEN">影子隐藏</option>
              <option value="TAKEDOWN">已下架</option>
              <option value="DELETED">已删除</option>
            </select>
          </div>
          <label
            for="comments-filter-reported-only"
            class="flex h-9 items-center gap-2 rounded-md border border-input bg-background px-3 text-sm text-foreground"
          >
            <input
              id="comments-filter-reported-only"
              type="checkbox"
              class="size-4"
              :checked="filters.reportedOnly"
              @change="changeReportedOnly"
            />
            只看被举报
          </label>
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

        <div
          v-if="isPostIdInvalid"
          id="comments-post-id-error"
          role="alert"
          class="rounded-md border border-destructive/30 bg-destructive/5 px-3 py-2 text-sm text-destructive"
        >
          请输入合法的作品 UUID
        </div>

        <template v-else>
          <div v-if="commentsQuery.isPending.value" class="space-y-2" aria-label="评论列表加载中">
            <Skeleton v-for="index in 5" :key="index" class="h-10 w-full" />
          </div>

          <div
            v-else-if="listError"
            role="alert"
            class="space-y-2 rounded-lg border border-destructive/30 bg-destructive/5 p-4 text-sm"
          >
            <p class="font-medium text-destructive">{{ listError.title }}</p>
            <p class="text-muted-foreground">{{ listError.detail }}</p>
            <Button type="button" variant="outline" size="sm" @click="commentsQuery.refetch()">
              重新加载
            </Button>
          </div>

          <div
            v-else-if="pageData && pageData.items.length === 0"
            class="rounded-lg border border-dashed border-border py-10 text-center text-sm text-muted-foreground"
          >
            当前条件下没有评论。
          </div>

          <template v-else-if="pageData">
            <div class="overflow-x-auto rounded-lg border border-border">
              <table class="w-full text-left text-sm" aria-label="后台评论列表">
                <thead class="bg-muted/50 text-xs text-muted-foreground">
                  <tr>
                    <th scope="col" class="px-4 py-2.5 font-medium">评论</th>
                    <th scope="col" class="px-4 py-2.5 font-medium">作者</th>
                    <th scope="col" class="px-4 py-2.5 font-medium">所属作品</th>
                    <th scope="col" class="px-4 py-2.5 font-medium">状态</th>
                    <th scope="col" class="px-4 py-2.5 font-medium">举报</th>
                    <th scope="col" class="px-4 py-2.5 font-medium">发布时间</th>
                    <th scope="col" class="px-4 py-2.5 text-right font-medium">操作</th>
                  </tr>
                </thead>
                <tbody class="divide-y divide-border">
                  <tr v-for="comment in pageData.items" :key="comment.commentId">
                    <td class="max-w-md px-4 py-2.5">
                      <p class="whitespace-pre-wrap break-words text-foreground">
                        {{ comment.content }}
                      </p>
                      <p class="mt-1 font-mono text-[10px] text-muted-foreground">
                        {{ comment.commentId }}
                      </p>
                      <div v-if="comment.rootId" class="mt-2 space-y-1">
                        <Badge variant="outline">二级回复</Badge>
                        <p class="text-xs text-muted-foreground">
                          二级回复的公开展示同时受所属一级评论状态支配
                        </p>
                      </div>
                    </td>
                    <td class="px-4 py-2.5 text-xs text-muted-foreground">
                      <p class="font-medium text-foreground">{{ comment.nickname }}</p>
                      <p class="mt-1 font-mono text-[10px]">{{ comment.userId }}</p>
                    </td>
                    <td class="max-w-48 px-4 py-2.5">
                      <span class="break-all font-mono text-[10px] text-muted-foreground">
                        {{ comment.postId }}
                      </span>
                    </td>
                    <td class="px-4 py-2.5">
                      <Badge
                        :variant="
                          comment.status === 'NORMAL'
                            ? 'secondary'
                            : comment.status === 'SHADOW_HIDDEN'
                              ? 'outline'
                              : comment.status === 'TAKEDOWN'
                                ? 'destructive'
                                : 'outline'
                        "
                      >
                        {{ STATUS_LABELS[comment.status] ?? comment.status }}
                      </Badge>
                    </td>
                    <td class="max-w-56 px-4 py-2.5">
                      <template v-if="comment.reportCount > 0">
                        <Badge variant="destructive">{{ comment.reportCount }} 次举报</Badge>
                        <p
                          class="mt-1 truncate text-xs text-muted-foreground"
                          :title="comment.latestReportReason ?? ''"
                        >
                          {{ comment.latestReportReason || "未填写原因" }}
                        </p>
                      </template>
                      <span v-else class="text-xs text-muted-foreground">—</span>
                    </td>
                    <td class="px-4 py-2.5 text-xs text-muted-foreground tabular-nums">
                      {{ formatTime(comment.createdAt) }}
                    </td>
                    <td class="px-4 py-2.5 text-right">
                      <div class="inline-flex flex-wrap items-center justify-end gap-1.5">
                        <template v-if="comment.status === 'NORMAL'">
                          <Button
                            type="button"
                            variant="outline"
                            size="sm"
                            :aria-label="`下架评论 ${comment.commentId}`"
                            @click="askTakedown(comment)"
                          >
                            <ShieldBan class="size-3.5" aria-hidden="true" />
                            下架
                          </Button>
                        </template>
                        <template v-else-if="comment.status === 'SHADOW_HIDDEN'">
                          <Button
                            type="button"
                            variant="outline"
                            size="sm"
                            :aria-label="`审核通过评论 ${comment.commentId}`"
                            :disabled="restoreMutation.isPending.value"
                            @click="restore(comment)"
                          >
                            <CheckCircle2 class="size-3.5" aria-hidden="true" />
                            审核通过
                          </Button>
                          <Button
                            type="button"
                            variant="outline"
                            size="sm"
                            :aria-label="`下架评论 ${comment.commentId}`"
                            @click="askTakedown(comment)"
                          >
                            <ShieldBan class="size-3.5" aria-hidden="true" />
                            下架
                          </Button>
                        </template>
                        <Button
                          v-else-if="comment.status === 'TAKEDOWN'"
                          type="button"
                          variant="outline"
                          size="sm"
                          :aria-label="`恢复评论 ${comment.commentId}`"
                          :disabled="restoreMutation.isPending.value"
                          @click="restore(comment)"
                        >
                          <RotateCcw class="size-3.5" aria-hidden="true" />
                          恢复
                        </Button>
                        <span
                          v-else-if="comment.status === 'DELETED'"
                          class="text-xs text-muted-foreground"
                        >
                          用户已删
                        </span>
                      </div>
                    </td>
                  </tr>
                </tbody>
              </table>
            </div>

            <div
              class="flex flex-wrap items-center justify-between gap-2 text-xs text-muted-foreground"
            >
              <span>第 {{ pageData.page }} / {{ totalPages }} 页，共 {{ pageData.total }} 条</span>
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
        </template>
      </CardContent>
    </Card>

    <Dialog :open="takedownTarget !== null" @update:open="setTakedownDialogOpen">
      <DialogContent class="max-w-md">
        <DialogHeader>
          <DialogTitle>下架评论</DialogTitle>
          <DialogDescription>
            下架后该评论不再公开展示，可由其他管理员恢复。评论内容仍保留在后台审计列表中。
          </DialogDescription>
        </DialogHeader>
        <p class="rounded-md bg-muted/40 px-3 py-2 text-sm text-muted-foreground">
          {{ takedownTarget?.content }}
        </p>
        <div
          v-if="modalError"
          role="alert"
          class="rounded-md border border-destructive/30 bg-destructive/5 px-3 py-2 text-sm text-destructive"
        >
          {{ modalError }}
        </div>
        <DialogFooter>
          <Button type="button" variant="outline" @click="setTakedownDialogOpen(false)">
            取消
          </Button>
          <Button
            type="button"
            variant="destructive"
            :disabled="takedownMutation.isPending.value"
            @click="confirmTakedown"
          >
            {{ takedownMutation.isPending.value ? "正在下架…" : "确认下架" }}
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  </section>
</template>
