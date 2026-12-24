<script setup lang="ts">
import type { ListPostsParams, PostAdminSummary } from "@landfall/shared";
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
import { MessageSquare, RefreshCw, RotateCcw, Search, ShieldBan, Trash2 } from "@lucide/vue";
import { computed, ref, watch } from "vue";
import { useRoute, useRouter, type LocationQuery, type LocationQueryRaw } from "vue-router";
import { ADMIN_PERMISSIONS } from "@/auth/permissions";
import { describeAdminApiError } from "@/lib/admin-api-error";
import { useAdminSessionStore } from "@/stores/admin-session";
import {
  useAdminPostsQuery,
  useDeleteAdminPostMutation,
  useRestorePostMutation,
  useTakedownPostMutation,
} from "./queries";

const PAGE_SIZE = 10;

type PostStatusFilter = "" | "PUBLISHED" | "TAKEDOWN" | "DELETED";
type PostTypeFilter = "" | "TEXT" | "IMAGE" | "VIDEO";

const route = useRoute();
const router = useRouter();
const session = useAdminSessionStore();

function readQuery(value: LocationQuery[string]): string {
  return Array.isArray(value) ? (value[0] ?? "") : (value ?? "");
}

const filters = computed(() => {
  const rawStatus = readQuery(route.query.status);
  const status: PostStatusFilter =
    rawStatus === "PUBLISHED" || rawStatus === "TAKEDOWN" || rawStatus === "DELETED"
      ? rawStatus
      : "";
  const rawType = readQuery(route.query.type);
  const type: PostTypeFilter =
    rawType === "TEXT" || rawType === "IMAGE" || rawType === "VIDEO" ? rawType : "";
  const parsedPage = Number(readQuery(route.query.page));
  return {
    keyword: readQuery(route.query.keyword).trim(),
    status,
    type,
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
  if (next.status) {
    query.status = next.status;
  }
  if (next.type) {
    query.type = next.type;
  }
  if (next.page > 1) {
    query.page = String(next.page);
  }
  void router.replace({ query });
}

const params = computed<ListPostsParams>(() => ({
  keyword: filters.value.keyword || undefined,
  status: filters.value.status || undefined,
  postType: filters.value.type || undefined,
  page: filters.value.page,
  pageSize: PAGE_SIZE,
}));

const postsQuery = useAdminPostsQuery(params);
const takedownMutation = useTakedownPostMutation();
const restoreMutation = useRestorePostMutation();
const deleteMutation = useDeleteAdminPostMutation();

const pageData = computed(() => postsQuery.data.value ?? null);
const totalPages = computed(() => {
  if (!pageData.value || pageData.value.total === 0) {
    return 1;
  }
  return Math.max(1, Math.ceil(pageData.value.total / (pageData.value.pageSize || PAGE_SIZE)));
});
const listError = computed(() =>
  postsQuery.isError.value ? describeAdminApiError(postsQuery.error.value) : null,
);
const actionError = ref<string | null>(null);
const modalError = ref<string | null>(null);
const confirmation = ref<{
  open: boolean;
  title: string;
  description: string;
  run: (() => Promise<void>) | null;
}>({ open: false, title: "", description: "", run: null });

const STATUS_LABELS: Record<string, string> = {
  PUBLISHED: "已发布",
  TAKEDOWN: "已下架",
  DELETED: "已删除",
};

const VISIBILITY_LABELS: Record<string, string> = {
  PUBLIC: "公开",
  FRIENDS: "仅好友",
  PRIVATE: "仅自己",
};

const TYPE_LABELS: Record<string, string> = {
  TEXT: "纯文",
  IMAGE: "图文",
  VIDEO: "视频",
};

function applyKeyword(): void {
  applyFilters({ keyword: keywordDraft.value.trim(), page: 1 });
}

function resetFilters(): void {
  keywordDraft.value = "";
  applyFilters({ keyword: "", status: "", type: "", page: 1 });
}

/** 即时筛选入口：丢弃未提交的关键词草稿，避免输入框与已生效条件不一致。 */
function discardKeywordDraft(): void {
  keywordDraft.value = filters.value.keyword;
}

function changeStatus(event: Event): void {
  const status = (event.target as HTMLSelectElement).value as PostStatusFilter;
  discardKeywordDraft();
  applyFilters({ status, page: 1 });
}

function changeType(event: Event): void {
  const type = (event.target as HTMLSelectElement).value as PostTypeFilter;
  discardKeywordDraft();
  applyFilters({ type, page: 1 });
}

function goToPage(next: number): void {
  applyFilters({ page: Math.min(Math.max(1, next), totalPages.value) });
}

watch(
  () =>
    [
      pageData.value,
      postsQuery.isFetching.value,
      postsQuery.isPlaceholderData.value,
      filters.value.page,
    ] as const,
  ([data, isFetching, isPlaceholderData, page]) => {
    if (data && !isFetching && !isPlaceholderData && page > totalPages.value) {
      applyFilters({ page: totalPages.value });
    }
  },
  { immediate: true },
);

const canViewComments = computed(() => session.has(ADMIN_PERMISSIONS.comment));

function viewComments(post: PostAdminSummary): void {
  void router.push({ name: "admin-comments", query: { postId: post.postId } });
}

function askTakedown(post: PostAdminSummary): void {
  modalError.value = null;
  confirmation.value = {
    open: true,
    title: "下架作品",
    description: `下架「${post.title ?? "未命名作品"}」后，该作品在用户端立即不可见；可见性设置保持原样，可随时恢复。`,
    run: async () => {
      await takedownMutation.mutateAsync(post.postId ?? "");
    },
  };
}

function askDelete(post: PostAdminSummary): void {
  modalError.value = null;
  confirmation.value = {
    open: true,
    title: "逻辑删除作品",
    description: `删除「${post.title ?? "未命名作品"}」后，作者在「我的作品」中仍可见，公开页与详情页不再返回该作品。`,
    run: async () => {
      await deleteMutation.mutateAsync(post.postId ?? "");
    },
  };
}

async function restore(post: PostAdminSummary): Promise<void> {
  actionError.value = null;
  try {
    await restoreMutation.mutateAsync(post.postId ?? "");
  } catch (error) {
    actionError.value = describeAdminApiError(error).detail;
  }
}

async function runConfirmation(): Promise<void> {
  const run = confirmation.value.run;
  if (!run) {
    return;
  }
  modalError.value = null;
  try {
    await run();
    confirmation.value = { ...confirmation.value, open: false };
  } catch (error) {
    modalError.value = describeAdminApiError(error).detail;
  }
}

function setConfirmationOpen(open: boolean): void {
  confirmation.value = { ...confirmation.value, open };
  if (!open) {
    modalError.value = null;
  }
}

function formatTime(iso?: string): string {
  return iso ? new Date(iso).toLocaleString("zh-CN", { hour12: false }) : "—";
}
</script>

<template>
  <section class="space-y-6" aria-label="后台作品管理">
    <header class="flex flex-col gap-3 sm:flex-row sm:items-center sm:justify-between">
      <div class="space-y-1">
        <div class="flex flex-wrap items-center gap-2">
          <h1 class="text-2xl font-semibold tracking-tight text-foreground">作品管理</h1>
          <Badge variant="outline">下架不覆盖可见性</Badge>
        </div>
        <p class="text-sm text-muted-foreground">
          按状态、形态与关键词筛选全站作品，下架违规内容或恢复上架；治理动作提交给包 2
          的作品门面执行。
        </p>
      </div>
      <Button
        type="button"
        variant="outline"
        aria-label="刷新作品列表"
        :disabled="postsQuery.isFetching.value"
        @click="postsQuery.refetch()"
      >
        <RefreshCw
          class="size-4"
          :class="{ 'animate-spin': postsQuery.isFetching.value }"
          aria-hidden="true"
        />
        刷新
      </Button>
    </header>

    <Card>
      <CardHeader class="space-y-4">
        <div class="flex flex-wrap items-center justify-between gap-2">
          <div>
            <CardTitle class="text-base">全站作品</CardTitle>
            <CardDescription>支持标题/正文关键词、状态与形态组合筛选</CardDescription>
          </div>
          <Badge v-if="pageData" variant="secondary">共 {{ pageData.total }} 篇</Badge>
        </div>

        <form class="flex flex-wrap items-end gap-3" @submit.prevent="applyKeyword">
          <div class="min-w-52 flex-1 space-y-1">
            <Label for="posts-filter-keyword">关键词</Label>
            <Input
              id="posts-filter-keyword"
              v-model="keywordDraft"
              placeholder="标题或正文关键词"
              autocomplete="off"
            />
          </div>
          <div class="w-36 space-y-1">
            <Label for="posts-filter-status">作品状态</Label>
            <select
              id="posts-filter-status"
              :value="filters.status"
              class="flex h-9 w-full rounded-md border border-input bg-background px-3 py-1 text-sm text-foreground"
              @change="changeStatus"
            >
              <option value="">全部状态</option>
              <option value="PUBLISHED">已发布</option>
              <option value="TAKEDOWN">已下架</option>
              <option value="DELETED">已删除</option>
            </select>
          </div>
          <div class="w-32 space-y-1">
            <Label for="posts-filter-type">作品形态</Label>
            <select
              id="posts-filter-type"
              :value="filters.type"
              class="flex h-9 w-full rounded-md border border-input bg-background px-3 py-1 text-sm text-foreground"
              @change="changeType"
            >
              <option value="">全部形态</option>
              <option value="TEXT">纯文</option>
              <option value="IMAGE">图文</option>
              <option value="VIDEO">视频</option>
            </select>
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

        <div v-if="postsQuery.isPending.value" class="space-y-2" aria-label="作品列表加载中">
          <Skeleton v-for="index in 5" :key="index" class="h-10 w-full" />
        </div>

        <div
          v-else-if="listError"
          role="alert"
          class="space-y-2 rounded-lg border border-destructive/30 bg-destructive/5 p-4 text-sm"
        >
          <p class="font-medium text-destructive">{{ listError.title }}</p>
          <p class="text-muted-foreground">{{ listError.detail }}</p>
          <Button type="button" variant="outline" size="sm" @click="postsQuery.refetch()">
            重新加载
          </Button>
        </div>

        <div
          v-else-if="pageData && pageData.items.length === 0"
          class="rounded-lg border border-dashed border-border py-10 text-center text-sm text-muted-foreground"
        >
          当前条件下没有作品。
        </div>

        <template v-else-if="pageData">
          <div class="overflow-x-auto rounded-lg border border-border">
            <table class="w-full text-left text-sm" aria-label="后台作品列表">
              <thead class="bg-muted/50 text-xs text-muted-foreground">
                <tr>
                  <th scope="col" class="px-4 py-2.5 font-medium">作品</th>
                  <th scope="col" class="px-4 py-2.5 font-medium">作者</th>
                  <th scope="col" class="px-4 py-2.5 font-medium">形态</th>
                  <th scope="col" class="px-4 py-2.5 font-medium">可见性</th>
                  <th scope="col" class="px-4 py-2.5 font-medium">状态</th>
                  <th scope="col" class="px-4 py-2.5 font-medium">发布时间</th>
                  <th scope="col" class="px-4 py-2.5 text-right font-medium">操作</th>
                </tr>
              </thead>
              <tbody class="divide-y divide-border">
                <tr v-for="post in pageData.items" :key="post.postId">
                  <td class="max-w-64 px-4 py-2.5">
                    <p class="truncate font-medium text-foreground">{{ post.title }}</p>
                    <p class="font-mono text-[10px] text-muted-foreground">{{ post.postId }}</p>
                  </td>
                  <td class="px-4 py-2.5 text-xs text-muted-foreground">
                    {{ post.authorNickname }}
                  </td>
                  <td class="px-4 py-2.5">
                    <Badge variant="outline">{{
                      TYPE_LABELS[post.postType ?? ""] ?? post.postType
                    }}</Badge>
                  </td>
                  <td class="px-4 py-2.5 text-xs text-muted-foreground">
                    {{ VISIBILITY_LABELS[post.visibility ?? ""] ?? post.visibility }}
                  </td>
                  <td class="px-4 py-2.5">
                    <Badge
                      :variant="
                        post.status === 'PUBLISHED'
                          ? 'secondary'
                          : post.status === 'TAKEDOWN'
                            ? 'destructive'
                            : 'outline'
                      "
                    >
                      {{ STATUS_LABELS[post.status ?? ""] ?? post.status }}
                    </Badge>
                  </td>
                  <td class="px-4 py-2.5 text-xs text-muted-foreground tabular-nums">
                    {{ formatTime(post.createdAt) }}
                  </td>
                  <td class="px-4 py-2.5 text-right">
                    <div class="inline-flex flex-wrap items-center justify-end gap-1.5">
                      <Button
                        v-if="canViewComments"
                        type="button"
                        variant="ghost"
                        size="sm"
                        :aria-label="`查看作品 ${post.title} 的评论`"
                        @click="viewComments(post)"
                      >
                        <MessageSquare class="size-3.5" aria-hidden="true" />
                        查看评论
                      </Button>
                      <Button
                        v-if="post.status === 'PUBLISHED'"
                        type="button"
                        variant="outline"
                        size="sm"
                        :aria-label="`下架作品 ${post.title}`"
                        @click="askTakedown(post)"
                      >
                        <ShieldBan class="size-3.5" aria-hidden="true" />
                        下架
                      </Button>
                      <Button
                        v-else-if="post.status === 'TAKEDOWN'"
                        type="button"
                        variant="outline"
                        size="sm"
                        :aria-label="`恢复作品 ${post.title}`"
                        :disabled="restoreMutation.isPending.value"
                        @click="restore(post)"
                      >
                        <RotateCcw class="size-3.5" aria-hidden="true" />
                        恢复上架
                      </Button>
                      <Button
                        type="button"
                        variant="ghost"
                        size="sm"
                        class="text-destructive hover:text-destructive"
                        :aria-label="`删除作品 ${post.title}`"
                        :disabled="post.status === 'DELETED'"
                        @click="askDelete(post)"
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
            <span>第 {{ pageData.page }} / {{ totalPages }} 页，共 {{ pageData.total }} 篇</span>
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

    <Dialog :open="confirmation.open" @update:open="setConfirmationOpen">
      <DialogContent class="max-w-md">
        <DialogHeader>
          <DialogTitle>{{ confirmation.title }}</DialogTitle>
          <DialogDescription>{{ confirmation.description }}</DialogDescription>
        </DialogHeader>
        <div
          v-if="modalError"
          role="alert"
          class="rounded-md border border-destructive/30 bg-destructive/5 px-3 py-2 text-sm text-destructive"
        >
          {{ modalError }}
        </div>
        <DialogFooter>
          <Button type="button" variant="outline" @click="setConfirmationOpen(false)">
            取消
          </Button>
          <Button
            type="button"
            variant="destructive"
            :disabled="takedownMutation.isPending.value || deleteMutation.isPending.value"
            @click="runConfirmation"
            >确认执行</Button
          >
        </DialogFooter>
      </DialogContent>
    </Dialog>
  </section>
</template>
