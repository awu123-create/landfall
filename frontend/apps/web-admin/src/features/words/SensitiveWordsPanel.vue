<script setup lang="ts">
import type { SensitiveWordResp, SensitiveWordRespLevel } from "@landfall/shared";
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
  DialogHeader,
  DialogTitle,
  Input,
  Label,
  Skeleton,
  Textarea,
} from "@landfall/ui";
import {
  AlertCircle,
  CheckCircle2,
  Pencil,
  Plus,
  RefreshCw,
  Search,
  ShieldAlert,
  Trash2,
} from "@lucide/vue";
import { computed, ref, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import {
  useCheckSensitiveTextMutation,
  useCreateSensitiveWordMutation,
  useDeleteSensitiveWordMutation,
  useSensitiveWordsQuery,
  useUpdateSensitiveWordMutation,
} from "./queries";
import SensitiveWordFormBody from "./SensitiveWordFormBody.vue";
import {
  buildWordQueryFromFilters,
  describeModerationError,
  formatWordTimestamp,
  LEVEL_LABELS,
  parseWordFiltersFromQuery,
  type SensitiveWordFilters,
  type WordDraftInput,
} from "./word-helpers";

const route = useRoute();
const router = useRouter();

const filters = computed<SensitiveWordFilters>(() => parseWordFiltersFromQuery(route.query));
const keywordDraft = ref(filters.value.keyword);
watch(
  () => filters.value.keyword,
  (next) => {
    keywordDraft.value = next;
  },
);

const wordsQuery = useSensitiveWordsQuery(filters);
const createMutation = useCreateSensitiveWordMutation();
const updateMutation = useUpdateSensitiveWordMutation();
const deleteMutation = useDeleteSensitiveWordMutation();
const checkMutation = useCheckSensitiveTextMutation();

const pageData = computed(() => wordsQuery.data.value ?? null);
const listError = computed(() =>
  wordsQuery.isError.value ? describeModerationError(wordsQuery.error.value) : null,
);
const totalPages = computed(() => {
  if (!pageData.value || pageData.value.total === 0) {
    return 1;
  }
  return Math.max(1, Math.ceil(pageData.value.total / pageData.value.pageSize));
});

watch(
  () =>
    [
      pageData.value,
      wordsQuery.isFetching.value,
      wordsQuery.isPlaceholderData.value,
      filters.value.page,
    ] as const,
  ([data, isFetching, isPlaceholderData, page]) => {
    if (data && !isFetching && !isPlaceholderData && page > totalPages.value) {
      applyFilters({ page: totalPages.value });
    }
  },
  { immediate: true },
);

const isDialogOpen = ref(false);
const editingWord = ref<SensitiveWordResp | null>(null);
const actionError = ref<string | null>(null);
const sampleText = ref("");

const activeMutationError = computed(() =>
  editingWord.value ? updateMutation.error.value : createMutation.error.value,
);
const isFormSubmitting = computed(
  () => createMutation.isPending.value || updateMutation.isPending.value,
);

function applyFilters(patch: Partial<SensitiveWordFilters>): void {
  const merged: SensitiveWordFilters = {
    ...filters.value,
    ...patch,
  };
  void router.replace({ query: buildWordQueryFromFilters(merged) });
}

function handleSearchSubmit(): void {
  applyFilters({ keyword: keywordDraft.value.trim(), page: 1 });
}

function handleResetFilters(): void {
  keywordDraft.value = "";
  applyFilters({ keyword: "", level: "", enabled: "all", page: 1 });
}

/** 即时筛选入口：丢弃未提交的关键词草稿，避免输入框与已生效条件不一致。 */
function discardKeywordDraft(): void {
  keywordDraft.value = filters.value.keyword;
}

function handleLevelChange(event: Event): void {
  const value = (event.target as HTMLSelectElement).value as SensitiveWordRespLevel | "";
  discardKeywordDraft();
  applyFilters({ level: value, page: 1 });
}

function handleEnabledChange(event: Event): void {
  const value = (event.target as HTMLSelectElement).value as "all" | "true" | "false";
  discardKeywordDraft();
  applyFilters({ enabled: value, page: 1 });
}

function openCreateDialog(): void {
  editingWord.value = null;
  createMutation.reset();
  updateMutation.reset();
  isDialogOpen.value = true;
}

function openEditDialog(item: SensitiveWordResp): void {
  editingWord.value = item;
  createMutation.reset();
  updateMutation.reset();
  isDialogOpen.value = true;
}

function closeDialog(): void {
  isDialogOpen.value = false;
}

async function handleFormSubmit(payload: WordDraftInput): Promise<void> {
  actionError.value = null;
  try {
    if (editingWord.value) {
      await updateMutation.mutateAsync({
        wordId: editingWord.value.wordId,
        payload,
      });
    } else {
      await createMutation.mutateAsync(payload);
    }
    isDialogOpen.value = false;
  } catch {
    // 错误已通过 activeMutationError 在表单内提示
  }
}

async function handleToggleEnabled(item: SensitiveWordResp): Promise<void> {
  actionError.value = null;
  try {
    await updateMutation.mutateAsync({
      wordId: item.wordId,
      payload: {
        word: item.word,
        level: item.level,
        category: item.category,
        enabled: !item.enabled,
      },
    });
  } catch (error) {
    actionError.value = describeModerationError(error).detail;
  }
}

async function handleDelete(item: SensitiveWordResp): Promise<void> {
  actionError.value = null;
  try {
    await deleteMutation.mutateAsync(item.wordId);
  } catch (error) {
    actionError.value = describeModerationError(error).detail;
  }
}

async function handleCheckSample(): Promise<void> {
  const trimmed = sampleText.value.trim();
  if (!trimmed) {
    return;
  }
  try {
    await checkMutation.mutateAsync({ text: trimmed });
  } catch {
    // 错误通过 checkMutation.error 展示
  }
}
</script>

<template>
  <section class="space-y-6" aria-label="敏感词库管理">
    <header class="flex flex-col gap-3 sm:flex-row sm:items-center sm:justify-between">
      <div class="space-y-1">
        <div class="flex flex-wrap items-center gap-2">
          <h1 class="text-2xl font-semibold tracking-tight text-foreground">敏感词库管理</h1>
          <Badge variant="outline">DFA + Redis 热更新</Badge>
        </div>
        <p class="text-sm text-muted-foreground">
          新增、修改、启停或删除词条后立即自增 Redis 版本号，前台发帖与注册实时生效。
        </p>
      </div>

      <div class="flex flex-wrap items-center gap-2">
        <Button
          type="button"
          variant="outline"
          aria-label="刷新敏感词列表"
          :disabled="wordsQuery.isFetching.value"
          @click="wordsQuery.refetch()"
        >
          <RefreshCw
            class="size-4"
            :class="{ 'animate-spin': wordsQuery.isFetching.value }"
            aria-hidden="true"
          />
          刷新
        </Button>
        <Button type="button" @click="openCreateDialog">
          <Plus class="size-4" aria-hidden="true" />
          新增敏感词
        </Button>
      </div>
    </header>

    <Card>
      <CardHeader class="pb-3">
        <div class="flex items-center gap-2">
          <ShieldAlert class="size-4 text-muted-foreground" aria-hidden="true" />
          <CardTitle class="text-base">在线 DFA 实时检测</CardTitle>
        </div>
        <CardDescription>
          输入任意文案验证当前内存前缀树的热更新效果（命中后返回全部词条与最高级别）
        </CardDescription>
      </CardHeader>
      <CardContent class="space-y-3">
        <form class="space-y-3" @submit.prevent="handleCheckSample">
          <div class="space-y-1.5">
            <Label for="dfa-test-text">待检测文本</Label>
            <Textarea
              id="dfa-test-text"
              v-model="sampleText"
              rows="2"
              placeholder="输入一段作品标题、正文或标签，点击立即检测..."
            />
          </div>
          <div class="flex flex-wrap items-center gap-3">
            <Button
              type="submit"
              variant="secondary"
              :disabled="checkMutation.isPending.value || !sampleText.trim()"
            >
              {{ checkMutation.isPending.value ? "检测中..." : "立即检测" }}
            </Button>
            <div v-if="checkMutation.data.value" class="flex flex-wrap items-center gap-2 text-sm">
              <template v-if="checkMutation.data.value.hit">
                <Badge variant="destructive">
                  命中（{{
                    checkMutation.data.value.highestLevel
                      ? LEVEL_LABELS[checkMutation.data.value.highestLevel]
                      : "敏感"
                  }}）
                </Badge>
                <span class="text-muted-foreground">
                  命中词：{{ checkMutation.data.value.matches.map((item) => item.word).join("、") }}
                </span>
              </template>
              <span v-else class="inline-flex items-center gap-1.5 text-sm text-foreground">
                <CheckCircle2 class="size-4 text-emerald-600" aria-hidden="true" />
                检测通过，未命中启用中的敏感词
              </span>
            </div>
            <p
              v-else-if="checkMutation.isError.value"
              role="alert"
              class="text-xs text-destructive"
            >
              {{ describeModerationError(checkMutation.error.value).detail }}
            </p>
          </div>
        </form>
      </CardContent>
    </Card>

    <Card>
      <CardHeader class="space-y-4">
        <div class="flex flex-wrap items-center justify-between gap-2">
          <div>
            <CardTitle class="text-base">词条列表</CardTitle>
            <CardDescription> 支持按词条/分类模糊检索与级别、启停状态组合筛选 </CardDescription>
          </div>
          <Badge v-if="pageData" variant="secondary">共 {{ pageData.total }} 条</Badge>
        </div>

        <form class="flex flex-wrap items-end gap-3" @submit.prevent="handleSearchSubmit">
          <div class="min-w-52 flex-1 space-y-1">
            <Label for="words-filter-keyword">关键词</Label>
            <Input
              id="words-filter-keyword"
              v-model="keywordDraft"
              placeholder="搜索敏感词或分类..."
              autocomplete="off"
            />
          </div>

          <div class="w-40 space-y-1">
            <Label for="words-filter-level">敏感级别</Label>
            <select
              id="words-filter-level"
              :value="filters.level"
              class="flex h-9 w-full rounded-md border border-input bg-background px-3 py-1 text-sm text-foreground"
              @change="handleLevelChange"
            >
              <option value="">全部级别</option>
              <option value="HIGH">高危拦截 (HIGH)</option>
              <option value="NORMAL">一般敏感 (NORMAL)</option>
            </select>
          </div>

          <div class="w-36 space-y-1">
            <Label for="words-filter-enabled">启用状态</Label>
            <select
              id="words-filter-enabled"
              :value="filters.enabled"
              class="flex h-9 w-full rounded-md border border-input bg-background px-3 py-1 text-sm text-foreground"
              @change="handleEnabledChange"
            >
              <option value="all">全部状态</option>
              <option value="true">已启用</option>
              <option value="false">已停用</option>
            </select>
          </div>

          <div class="flex items-center gap-2">
            <Button type="submit" variant="secondary">
              <Search class="size-4" aria-hidden="true" />
              搜索
            </Button>
            <Button type="button" variant="ghost" @click="handleResetFilters">重置</Button>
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

        <div v-if="wordsQuery.isPending.value" class="space-y-2" aria-label="敏感词列表加载中">
          <Skeleton v-for="idx in 5" :key="idx" class="h-10 w-full" />
        </div>

        <div
          v-else-if="listError"
          role="alert"
          class="space-y-3 rounded-lg border border-destructive/30 bg-destructive/5 p-4"
        >
          <div class="flex items-center gap-2 text-sm font-medium text-destructive">
            <AlertCircle class="size-4 shrink-0" aria-hidden="true" />
            {{ listError.title }}
          </div>
          <p class="text-sm text-muted-foreground">{{ listError.detail }}</p>
          <div class="flex flex-wrap items-center justify-between gap-2">
            <span v-if="listError.traceId" class="font-mono text-xs text-muted-foreground">
              traceId: {{ listError.traceId }}
            </span>
            <Button type="button" variant="outline" size="sm" @click="wordsQuery.refetch()">
              重新加载
            </Button>
          </div>
        </div>

        <div
          v-else-if="pageData && pageData.items.length === 0"
          class="rounded-lg border border-dashed border-border py-10 text-center text-sm text-muted-foreground"
        >
          当前条件下暂无敏感词，点击右上角「新增敏感词」添加词条。
        </div>

        <template v-else-if="pageData">
          <div class="overflow-x-auto rounded-lg border border-border">
            <table class="w-full text-left text-sm" aria-label="敏感词库列表">
              <thead class="bg-muted/50 text-xs text-muted-foreground">
                <tr>
                  <th scope="col" class="px-4 py-2.5 font-medium">敏感词</th>
                  <th scope="col" class="px-4 py-2.5 font-medium">处置级别</th>
                  <th scope="col" class="px-4 py-2.5 font-medium">分类</th>
                  <th scope="col" class="px-4 py-2.5 font-medium">状态</th>
                  <th scope="col" class="px-4 py-2.5 font-medium">更新时间</th>
                  <th scope="col" class="px-4 py-2.5 text-right font-medium">操作</th>
                </tr>
              </thead>
              <tbody class="divide-y divide-border">
                <tr v-for="item in pageData.items" :key="item.wordId">
                  <td class="px-4 py-2.5 font-mono text-xs font-medium text-foreground">
                    {{ item.word }}
                  </td>
                  <td class="px-4 py-2.5">
                    <Badge :variant="item.level === 'HIGH' ? 'destructive' : 'secondary'">
                      {{ LEVEL_LABELS[item.level] }}
                    </Badge>
                  </td>
                  <td class="px-4 py-2.5">
                    <Badge variant="outline">{{ item.category }}</Badge>
                  </td>
                  <td class="px-4 py-2.5">
                    <Badge :variant="item.enabled ? 'default' : 'secondary'">
                      {{ item.enabled ? "已启用" : "已停用" }}
                    </Badge>
                  </td>
                  <td class="px-4 py-2.5 text-xs text-muted-foreground tabular-nums">
                    {{ formatWordTimestamp(item.updatedAt) }}
                  </td>
                  <td class="px-4 py-2.5 text-right">
                    <div class="inline-flex items-center gap-1.5">
                      <Button
                        type="button"
                        variant="outline"
                        size="sm"
                        :aria-label="`${item.enabled ? '停用' : '启用'}敏感词 ${item.word}`"
                        :disabled="updateMutation.isPending.value"
                        @click="handleToggleEnabled(item)"
                      >
                        {{ item.enabled ? "停用" : "启用" }}
                      </Button>
                      <Button
                        type="button"
                        variant="ghost"
                        size="sm"
                        :aria-label="`编辑敏感词 ${item.word}`"
                        @click="openEditDialog(item)"
                      >
                        <Pencil class="size-3.5" aria-hidden="true" />
                        编辑
                      </Button>
                      <Button
                        type="button"
                        variant="ghost"
                        size="sm"
                        class="text-destructive hover:text-destructive"
                        :aria-label="`删除敏感词 ${item.word}`"
                        :disabled="deleteMutation.isPending.value"
                        @click="handleDelete(item)"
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
            <span>第 {{ pageData.page }} / {{ totalPages }} 页，共 {{ pageData.total }} 条</span>
            <div class="flex items-center gap-2">
              <Button
                type="button"
                variant="outline"
                size="sm"
                :disabled="pageData.page <= 1"
                @click="applyFilters({ page: pageData.page - 1 })"
              >
                上一页
              </Button>
              <Button
                type="button"
                variant="outline"
                size="sm"
                :disabled="!pageData.hasMore"
                @click="applyFilters({ page: pageData.page + 1 })"
              >
                下一页
              </Button>
            </div>
          </div>
        </template>
      </CardContent>
    </Card>

    <Dialog v-model:open="isDialogOpen">
      <DialogContent class="max-w-md">
        <DialogHeader>
          <DialogTitle>{{ editingWord ? "编辑敏感词" : "新增敏感词" }}</DialogTitle>
          <DialogDescription>
            词条保存后将自动写入数据库并推送 Redis 版本号触发全节点 DFA 热更新。
          </DialogDescription>
        </DialogHeader>
        <SensitiveWordFormBody
          v-if="isDialogOpen"
          :key="editingWord?.wordId ?? 'create'"
          :initial-word="editingWord"
          :is-submitting="isFormSubmitting"
          :submit-error="activeMutationError"
          @cancel="closeDialog"
          @submit="handleFormSubmit"
        />
      </DialogContent>
    </Dialog>
  </section>
</template>
