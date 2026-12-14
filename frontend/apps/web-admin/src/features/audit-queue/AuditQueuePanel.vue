<script setup lang="ts">
import type { AuditQueueItemResp } from "@landfall/shared";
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
  Textarea,
} from "@landfall/ui";
import { CheckCircle2, ClipboardCheck, History, RefreshCw, Search, ShieldBan } from "@lucide/vue";
import { computed, ref, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import { describeAdminApiError } from "@/lib/admin-api-error";
import {
  AUDIT_ACTION_LABELS,
  AUDIT_STATUS_LABELS,
  CONTENT_STATUS_LABELS,
  DECISION_SOURCE_LABELS,
  VISIBILITY_LABELS,
  auditStatusVariant,
  buildAuditQueryFromFilters,
  canApproveAuditItem,
  canRejectAuditItem,
  contentStatusVariant,
  isValidAuditTargetId,
  parseAuditFiltersFromQuery,
  type AuditFilters,
  type AuditStatusFilter,
  type AuditTab,
  type AuditTargetTypeFilter,
  type DecisionSourceFilter,
} from "./audit-helpers";
import {
  useApproveAuditMutation,
  useAuditQueueQuery,
  useAuditRecordsQuery,
  useRejectAuditMutation,
} from "./queries";

const route = useRoute();
const router = useRouter();
const filters = computed<AuditFilters>(() => parseAuditFiltersFromQuery(route.query));

const keywordDraft = ref(filters.value.keyword);
const targetIdDraft = ref(filters.value.targetId);

watch(
  () => [filters.value.keyword, filters.value.targetId] as const,
  ([keyword, targetId]) => {
    keywordDraft.value = keyword;
    targetIdDraft.value = targetId;
  },
);

const queueQuery = useAuditQueueQuery(filters);
const recordsQuery = useAuditRecordsQuery(filters);
const approveMutation = useApproveAuditMutation();
const rejectMutation = useRejectAuditMutation();

const activeData = computed(() =>
  filters.value.tab === "queue"
    ? (queueQuery.data.value ?? null)
    : (recordsQuery.data.value ?? null),
);
const totalPages = computed(() => {
  if (!activeData.value || activeData.value.total === 0) {
    return 1;
  }
  return Math.max(
    1,
    Math.ceil(activeData.value.total / (activeData.value.pageSize || filters.value.pageSize)),
  );
});

const isTargetIdInvalid = computed(
  () => filters.value.tab === "records" && !isValidAuditTargetId(filters.value.targetId),
);

const activeError = computed(() => {
  const query = filters.value.tab === "queue" ? queueQuery : recordsQuery;
  return query.isError.value ? describeAdminApiError(query.error.value) : null;
});

const isPending = computed(() =>
  filters.value.tab === "queue" ? queueQuery.isPending.value : recordsQuery.isPending.value,
);
const isFetching = computed(() =>
  filters.value.tab === "queue" ? queueQuery.isFetching.value : recordsQuery.isFetching.value,
);

type PendingDecision = {
  action: "approve" | "reject";
  item: AuditQueueItemResp;
};

const pendingDecision = ref<PendingDecision | null>(null);
const decisionReason = ref("");
const modalError = ref<string | null>(null);

const isMutating = computed(
  () => approveMutation.isPending.value || rejectMutation.isPending.value,
);

function applyFilters(patch: Partial<AuditFilters>): void {
  void router.replace({
    query: buildAuditQueryFromFilters({ ...filters.value, ...patch }),
  });
}

function switchTab(tab: AuditTab): void {
  applyFilters({ tab, page: 1 });
}

function applyQueueSearch(): void {
  applyFilters({ keyword: keywordDraft.value.trim(), page: 1 });
}

function applyRecordsSearch(): void {
  applyFilters({ targetId: targetIdDraft.value.trim(), page: 1 });
}

function resetFilters(): void {
  keywordDraft.value = "";
  targetIdDraft.value = "";
  applyFilters({
    targetType: "",
    auditStatus: "MANUAL_REVIEW",
    keyword: "",
    targetId: "",
    decisionSource: "",
    page: 1,
  });
}

function refreshCurrent(): void {
  if (filters.value.tab === "queue") {
    void queueQuery.refetch();
  } else {
    void recordsQuery.refetch();
  }
}

function inspectItemRecords(item: AuditQueueItemResp): void {
  targetIdDraft.value = item.targetId;
  applyFilters({
    tab: "records",
    targetType: item.targetType,
    targetId: item.targetId,
    decisionSource: "",
    page: 1,
  });
}

function openDecisionModal(item: AuditQueueItemResp, action: "approve" | "reject"): void {
  modalError.value = null;
  decisionReason.value = "";
  pendingDecision.value = { action, item };
}

function setDecisionDialogOpen(open: boolean): void {
  if (!open) {
    pendingDecision.value = null;
    decisionReason.value = "";
    modalError.value = null;
  }
}

async function confirmDecision(): Promise<void> {
  const decision = pendingDecision.value;
  if (!decision) {
    return;
  }
  modalError.value = null;
  const trimmedReason = decisionReason.value.trim();
  const req = trimmedReason ? { reason: trimmedReason } : undefined;
  try {
    if (decision.action === "approve") {
      await approveMutation.mutateAsync({
        targetType: decision.item.targetType,
        targetId: decision.item.targetId,
        req,
      });
    } else {
      await rejectMutation.mutateAsync({
        targetType: decision.item.targetType,
        targetId: decision.item.targetId,
        req,
      });
    }
    pendingDecision.value = null;
    decisionReason.value = "";
  } catch (error) {
    const described = describeAdminApiError(error);
    modalError.value = described.title;
  }
}

function formatTime(iso?: string): string {
  if (!iso) {
    return "—";
  }
  return iso.slice(0, 19).replace("T", " ");
}

function shortId(id: string): string {
  return id.length > 8 ? id.slice(0, 8) : id;
}

function goToPage(page: number): void {
  applyFilters({ page });
}
</script>

<template>
  <section class="flex flex-col gap-4" data-testid="audit-queue-panel">
    <Card>
      <CardHeader class="flex flex-col gap-3 sm:flex-row sm:items-center sm:justify-between">
        <div>
          <CardTitle class="flex items-center gap-2 text-lg">
            <ClipboardCheck class="size-5 text-brand" aria-hidden="true" />
            AI 复审队列与留痕
          </CardTitle>
          <CardDescription>
            复审 AI 标疑或影子隐藏的公开/互关内容；私密作品与用户已删除内容严格隔离。
          </CardDescription>
        </div>

        <div class="flex flex-wrap items-center gap-2">
          <Button
            type="button"
            size="sm"
            :variant="filters.tab === 'queue' ? 'default' : 'outline'"
            @click="switchTab('queue')"
          >
            <ClipboardCheck class="size-3.5" aria-hidden="true" />
            复审队列
          </Button>
          <Button
            type="button"
            size="sm"
            :variant="filters.tab === 'records' ? 'default' : 'outline'"
            @click="switchTab('records')"
          >
            <History class="size-3.5" aria-hidden="true" />
            审核留痕
          </Button>
          <Button
            type="button"
            variant="outline"
            size="sm"
            :disabled="isFetching"
            @click="refreshCurrent"
          >
            <RefreshCw :class="['size-3.5', isFetching ? 'animate-spin' : '']" aria-hidden="true" />
            刷新
          </Button>
        </div>
      </CardHeader>

      <CardContent class="flex flex-col gap-4">
        <form
          v-if="filters.tab === 'queue'"
          class="grid gap-3 rounded-lg border border-border/70 bg-muted/20 p-3 md:grid-cols-12"
          @submit.prevent="applyQueueSearch"
        >
          <div class="flex flex-col gap-1 md:col-span-3">
            <Label for="audit-target-type">对象类型</Label>
            <select
              id="audit-target-type"
              :value="filters.targetType"
              class="h-9 rounded-md border border-input bg-background px-2.5 text-sm"
              @change="
                applyFilters({
                  targetType: ($event.target as HTMLSelectElement).value as AuditTargetTypeFilter,
                  page: 1,
                })
              "
            >
              <option value="">全部类型</option>
              <option value="POST">作品 (POST)</option>
              <option value="COMMENT">评论 (COMMENT)</option>
            </select>
          </div>

          <div class="flex flex-col gap-1 md:col-span-3">
            <Label for="audit-status">审核状态</Label>
            <select
              id="audit-status"
              :value="filters.auditStatus"
              class="h-9 rounded-md border border-input bg-background px-2.5 text-sm"
              @change="
                applyFilters({
                  auditStatus: ($event.target as HTMLSelectElement).value as AuditStatusFilter,
                  page: 1,
                })
              "
            >
              <option value="MANUAL_REVIEW">待人工复审</option>
              <option value="ALL">全部审核状态</option>
              <option value="PENDING_AI">AI 审核中</option>
              <option value="AI_PASSED">AI 通过</option>
              <option value="AI_REJECTED">AI 拦截</option>
              <option value="MANUAL_PASSED">人工通过</option>
              <option value="MANUAL_REJECTED">人工驳回</option>
            </select>
          </div>

          <div class="flex flex-col gap-1 md:col-span-4">
            <Label for="audit-keyword">关键词</Label>
            <Input id="audit-keyword" v-model="keywordDraft" placeholder="搜索标题或正文" />
          </div>

          <div class="flex items-end gap-2 md:col-span-2">
            <Button type="submit" size="sm" class="flex-1">
              <Search class="size-3.5" aria-hidden="true" />
              筛选
            </Button>
            <Button type="button" size="sm" variant="outline" @click="resetFilters">重置</Button>
          </div>
        </form>

        <form
          v-else
          class="grid gap-3 rounded-lg border border-border/70 bg-muted/20 p-3 md:grid-cols-12"
          @submit.prevent="applyRecordsSearch"
        >
          <div class="flex flex-col gap-1 md:col-span-3">
            <Label for="record-target-type">对象类型</Label>
            <select
              id="record-target-type"
              :value="filters.targetType"
              class="h-9 rounded-md border border-input bg-background px-2.5 text-sm"
              @change="
                applyFilters({
                  targetType: ($event.target as HTMLSelectElement).value as AuditTargetTypeFilter,
                  page: 1,
                })
              "
            >
              <option value="">全部类型</option>
              <option value="POST">作品 (POST)</option>
              <option value="COMMENT">评论 (COMMENT)</option>
            </select>
          </div>

          <div class="flex flex-col gap-1 md:col-span-3">
            <Label for="record-source">裁决来源</Label>
            <select
              id="record-source"
              :value="filters.decisionSource"
              class="h-9 rounded-md border border-input bg-background px-2.5 text-sm"
              @change="
                applyFilters({
                  decisionSource: ($event.target as HTMLSelectElement)
                    .value as DecisionSourceFilter,
                  page: 1,
                })
              "
            >
              <option value="">全部来源</option>
              <option value="MANUAL">人工复审</option>
              <option value="AI">AI 合规</option>
              <option value="DFA">敏感词 DFA</option>
              <option value="SYSTEM">系统风控</option>
            </select>
          </div>

          <div class="flex flex-col gap-1 md:col-span-4">
            <Label for="record-target-id">对象 UUID（可选）</Label>
            <Input
              id="record-target-id"
              v-model="targetIdDraft"
              placeholder="输入精确作品/评论 ID"
            />
          </div>

          <div class="flex items-end gap-2 md:col-span-2">
            <Button type="submit" size="sm" class="flex-1">
              <Search class="size-3.5" aria-hidden="true" />
              查询
            </Button>
            <Button type="button" size="sm" variant="outline" @click="resetFilters">重置</Button>
          </div>
        </form>

        <div
          v-if="isTargetIdInvalid"
          role="alert"
          class="rounded-md border border-destructive/30 bg-destructive/5 px-3 py-2 text-sm text-destructive"
        >
          对象 UUID 格式不正确，请检查输入或点击重置。
        </div>

        <div
          v-else-if="activeError"
          role="alert"
          class="rounded-md border border-destructive/30 bg-destructive/5 px-3 py-2 text-sm text-destructive"
        >
          <p class="font-medium">{{ activeError.title }}</p>
          <p class="text-xs opacity-90">{{ activeError.detail }}</p>
        </div>

        <div v-else-if="isPending" class="space-y-2.5">
          <Skeleton class="h-12 w-full" />
          <Skeleton class="h-12 w-full" />
          <Skeleton class="h-12 w-full" />
        </div>

        <template v-else-if="filters.tab === 'queue' && queueQuery.data.value">
          <p
            v-if="queueQuery.data.value.items.length === 0"
            class="rounded-lg border border-dashed border-border py-10 text-center text-sm text-muted-foreground"
          >
            当前筛选条件下没有待复审内容。
          </p>

          <div v-else class="overflow-x-auto rounded-lg border border-border">
            <table class="w-full border-collapse text-left text-sm">
              <thead class="bg-muted/40 text-xs text-muted-foreground">
                <tr>
                  <th class="px-3 py-2.5 font-medium">对象</th>
                  <th class="px-3 py-2.5 font-medium">作者与内容</th>
                  <th class="px-3 py-2.5 font-medium">状态</th>
                  <th class="px-3 py-2.5 font-medium">最近裁决说明</th>
                  <th class="px-3 py-2.5 text-right font-medium">操作</th>
                </tr>
              </thead>
              <tbody class="divide-y divide-border/70">
                <tr
                  v-for="item in queueQuery.data.value.items"
                  :key="`${item.targetType}-${item.targetId}`"
                >
                  <td class="px-3 py-2.5 align-top">
                    <div class="flex flex-col gap-1">
                      <Badge variant="outline" class="w-fit text-xs">
                        {{ item.targetType === "POST" ? "作品" : "评论" }}
                      </Badge>
                      <span class="font-mono text-xs text-muted-foreground">
                        {{ shortId(item.targetId) }}
                      </span>
                    </div>
                  </td>
                  <td class="max-w-md px-3 py-2.5 align-top">
                    <div class="flex flex-col gap-1">
                      <div class="flex flex-wrap items-center gap-2 text-xs text-muted-foreground">
                        <span class="font-medium text-foreground">{{ item.authorNickname }}</span>
                        <span>{{ formatTime(item.createdAt) }}</span>
                        <span v-if="item.visibility">
                          可见性：{{ VISIBILITY_LABELS[item.visibility] ?? item.visibility }}
                        </span>
                      </div>
                      <p v-if="item.title" class="font-medium text-foreground">{{ item.title }}</p>
                      <p class="line-clamp-3 whitespace-pre-line text-xs text-foreground/85">
                        {{ item.content }}
                      </p>
                    </div>
                  </td>
                  <td class="px-3 py-2.5 align-top">
                    <div class="flex flex-col gap-1.5">
                      <Badge :variant="auditStatusVariant(item.auditStatus)" class="w-fit text-xs">
                        {{ AUDIT_STATUS_LABELS[item.auditStatus] ?? item.auditStatus }}
                      </Badge>
                      <Badge
                        :variant="contentStatusVariant(item.contentStatus)"
                        class="w-fit text-xs"
                      >
                        {{ CONTENT_STATUS_LABELS[item.contentStatus] ?? item.contentStatus }}
                      </Badge>
                    </div>
                  </td>
                  <td class="max-w-xs px-3 py-2.5 align-top text-xs text-muted-foreground">
                    <p v-if="item.latestSource" class="font-medium text-foreground/80">
                      {{ DECISION_SOURCE_LABELS[item.latestSource] ?? item.latestSource }}
                    </p>
                    <p class="line-clamp-2">{{ item.latestReason ?? "待管理员介入核查" }}</p>
                    <p v-if="item.latestAuditAt" class="mt-0.5 text-[11px]">
                      {{ formatTime(item.latestAuditAt) }}
                    </p>
                  </td>
                  <td class="px-3 py-2.5 text-right align-top">
                    <div class="flex flex-wrap justify-end gap-1.5">
                      <Button
                        v-if="canApproveAuditItem(item)"
                        type="button"
                        size="sm"
                        variant="outline"
                        :aria-label="`通过 ${item.targetType} ${item.targetId}`"
                        :disabled="isMutating"
                        @click="openDecisionModal(item, 'approve')"
                      >
                        <CheckCircle2 class="size-3.5" aria-hidden="true" />
                        通过
                      </Button>
                      <Button
                        v-if="canRejectAuditItem(item)"
                        type="button"
                        size="sm"
                        variant="destructive"
                        :aria-label="`驳回 ${item.targetType} ${item.targetId}`"
                        :disabled="isMutating"
                        @click="openDecisionModal(item, 'reject')"
                      >
                        <ShieldBan class="size-3.5" aria-hidden="true" />
                        驳回
                      </Button>
                      <Button
                        type="button"
                        size="sm"
                        variant="ghost"
                        :aria-label="`留痕 ${item.targetType} ${item.targetId}`"
                        @click="inspectItemRecords(item)"
                      >
                        <History class="size-3.5" aria-hidden="true" />
                        留痕
                      </Button>
                    </div>
                  </td>
                </tr>
              </tbody>
            </table>
          </div>
        </template>

        <template v-else-if="filters.tab === 'records' && recordsQuery.data.value">
          <p
            v-if="recordsQuery.data.value.items.length === 0"
            class="rounded-lg border border-dashed border-border py-10 text-center text-sm text-muted-foreground"
          >
            暂无匹配的审核留痕记录。
          </p>

          <div v-else class="overflow-x-auto rounded-lg border border-border">
            <table class="w-full border-collapse text-left text-sm">
              <thead class="bg-muted/40 text-xs text-muted-foreground">
                <tr>
                  <th class="px-3 py-2.5 font-medium">时间</th>
                  <th class="px-3 py-2.5 font-medium">对象</th>
                  <th class="px-3 py-2.5 font-medium">来源与动作</th>
                  <th class="px-3 py-2.5 font-medium">状态流转</th>
                  <th class="px-3 py-2.5 font-medium">操作人 / 模型</th>
                  <th class="px-3 py-2.5 font-medium">裁决理由</th>
                </tr>
              </thead>
              <tbody class="divide-y divide-border/70">
                <tr v-for="rec in recordsQuery.data.value.items" :key="rec.recordId">
                  <td class="whitespace-nowrap px-3 py-2.5 text-xs text-muted-foreground">
                    {{ formatTime(rec.createdAt) }}
                  </td>
                  <td class="px-3 py-2.5 text-xs">
                    <div class="flex flex-col gap-0.5">
                      <Badge variant="outline" class="w-fit text-xs">
                        {{ rec.targetType === "POST" ? "作品" : "评论" }}
                      </Badge>
                      <span class="font-mono text-muted-foreground">{{
                        shortId(rec.targetId)
                      }}</span>
                    </div>
                  </td>
                  <td class="px-3 py-2.5 text-xs">
                    <div class="flex flex-col gap-0.5">
                      <span class="font-medium text-foreground">
                        {{ DECISION_SOURCE_LABELS[rec.decisionSource] ?? rec.decisionSource }}
                      </span>
                      <span class="text-muted-foreground">
                        {{ AUDIT_ACTION_LABELS[rec.action] ?? rec.action }}
                      </span>
                    </div>
                  </td>
                  <td class="px-3 py-2.5 text-xs">
                    <p class="font-medium text-foreground">
                      {{ rec.fromAuditStatus ?? "—" }} → {{ rec.toAuditStatus }}
                    </p>
                    <p v-if="rec.toContentStatus" class="text-muted-foreground">
                      内容：{{ rec.fromContentStatus ?? "—" }} → {{ rec.toContentStatus }}
                    </p>
                  </td>
                  <td class="px-3 py-2.5 text-xs text-muted-foreground">
                    <span v-if="rec.operatorNickname">{{ rec.operatorNickname }}</span>
                    <span v-else-if="rec.modelName">{{ rec.modelName }}</span>
                    <span v-else>系统</span>
                  </td>
                  <td class="max-w-xs px-3 py-2.5 text-xs text-foreground/85">
                    {{ rec.reason }}
                  </td>
                </tr>
              </tbody>
            </table>
          </div>
        </template>

        <div
          v-if="activeData && !isTargetIdInvalid && !activeError"
          class="flex flex-wrap items-center justify-between gap-2 text-xs text-muted-foreground"
        >
          <span>第 {{ activeData.page }} / {{ totalPages }} 页，共 {{ activeData.total }} 条</span>
          <div class="flex items-center gap-2">
            <Button
              type="button"
              variant="outline"
              size="sm"
              :disabled="activeData.page <= 1"
              @click="goToPage(activeData.page - 1)"
            >
              上一页
            </Button>
            <Button
              type="button"
              variant="outline"
              size="sm"
              :disabled="!activeData.hasMore"
              @click="goToPage(activeData.page + 1)"
            >
              下一页
            </Button>
          </div>
        </div>
      </CardContent>
    </Card>

    <Dialog :open="pendingDecision !== null" @update:open="setDecisionDialogOpen">
      <DialogContent class="max-w-md">
        <DialogHeader>
          <DialogTitle>
            {{ pendingDecision?.action === "approve" ? "确认复审通过" : "确认复审驳回并下架" }}
          </DialogTitle>
          <DialogDescription>
            {{
              pendingDecision?.action === "approve"
                ? "通过后将恢复公开/正常状态并保留原有可见性设置，同步重算评论计数。"
                : "驳回后内容状态将转为下架，作者与公众不可见；原可见性不会被篡改。"
            }}
          </DialogDescription>
        </DialogHeader>

        <div class="flex flex-col gap-3">
          <div class="rounded-md bg-muted/40 px-3 py-2 text-xs text-muted-foreground">
            <p v-if="pendingDecision?.item.title" class="mb-1 font-medium text-foreground">
              {{ pendingDecision.item.title }}
            </p>
            <p class="line-clamp-4 whitespace-pre-line">{{ pendingDecision?.item.content }}</p>
          </div>

          <div class="flex flex-col gap-1.5">
            <Label for="audit-decision-reason">审核意见（可选）</Label>
            <Textarea
              id="audit-decision-reason"
              v-model="decisionReason"
              rows="3"
              placeholder="输入本次人工裁决说明，将写入审核留痕"
            />
          </div>

          <div
            v-if="modalError"
            role="alert"
            class="rounded-md border border-destructive/30 bg-destructive/5 px-3 py-2 text-sm text-destructive"
          >
            {{ modalError }}
          </div>
        </div>

        <DialogFooter>
          <Button type="button" variant="outline" @click="setDecisionDialogOpen(false)">
            取消
          </Button>
          <Button
            type="button"
            :variant="pendingDecision?.action === 'reject' ? 'destructive' : 'default'"
            :disabled="isMutating"
            @click="confirmDecision"
          >
            {{
              isMutating
                ? "提交中…"
                : pendingDecision?.action === "approve"
                  ? "确认通过"
                  : "确认驳回"
            }}
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  </section>
</template>
