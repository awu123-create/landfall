<script setup lang="ts">
import { isApiError, type PageResultCommentItemResp } from "@landfall/shared";
import { Button } from "@landfall/ui";
import { computed, ref, watch } from "vue";
import { useCurrentUserQuery } from "@/features/auth";
import { useAuthSessionStore } from "@/stores/auth-session";
import {
  useCommentLikeMutation,
  useCommentReportMutation,
  useCommentsQuery,
  useCreateCommentMutation,
  useDeleteCommentMutation,
  useRepliesQuery,
  type CommentSort,
} from "./queries";

const props = defineProps<{ postId: string }>();

const authSession = useAuthSessionStore();
const currentUserQuery = useCurrentUserQuery();
const content = ref("");
const replyTo = ref<{ commentId: string; rootId: string; nickname: string } | null>(null);
const expandedRootId = ref<string | null>(null);
const errorMessage = ref<string | null>(null);
const sort = ref<CommentSort>("LATEST");
const reportTarget = ref<{ commentId: string; nickname: string } | null>(null);
const reportPreset = ref<string | null>(null);
const reportOther = ref("");
const reportMessage = ref<string | null>(null);

interface LocalPending {
  generation: number;
  token: symbol;
}

/** 上下文世代：切帖或切号即递增，在途请求的迟到响应一律丢弃。 */
let contextGeneration = 0;
const createPending = ref<LocalPending | null>(null);
const deletePending = ref<(LocalPending & { commentId: string }) | null>(null);
const likePending = ref<(LocalPending & { commentId: string }) | null>(null);
const reportPending = ref<LocalPending | null>(null);

/** 举报预设原因：与产品约定一致；选「其他说明」时必须填写补充说明。 */
const REPORT_PRESETS = ["垃圾广告", "不友善言论", "违法违规", "其他说明"] as const;

const commentsQuery = useCommentsQuery(() => props.postId, sort);
const repliesQuery = useRepliesQuery(
  () => props.postId,
  () => expandedRootId.value ?? "",
);
const createMutation = useCreateCommentMutation(() => props.postId);
const deleteMutation = useDeleteCommentMutation(() => props.postId);
const commentLikeMutation = useCommentLikeMutation(() => props.postId);
const commentReportMutation = useCommentReportMutation(() => props.postId);

function flattenCommentPages(pages: readonly PageResultCommentItemResp[]) {
  const seen = new Set<string>();
  return pages.flatMap((page) =>
    page.items.filter((comment) => {
      if (seen.has(comment.commentId)) return false;
      seen.add(comment.commentId);
      return true;
    }),
  );
}

const viewerId = computed(() => currentUserQuery.data.value?.userId ?? null);
/**
 * /auth/me 返回前不知道当前访问者身份：暂隐删除与举报按钮，避免误把本人评论标成可举报。
 * 游客（无 token）不受影响：按钮保持可见，点击后拉起登录框。
 */
const isViewerResolved = computed(() => !authSession.token || currentUserQuery.isSuccess.value);
const reportResolvedReason = computed(() => {
  if (!reportPreset.value) return "";
  if (reportPreset.value === "其他说明") return reportOther.value.trim();
  return reportPreset.value;
});
const items = computed(() => flattenCommentPages(commentsQuery.data.value?.pages ?? []));
const total = computed(() => commentsQuery.data.value?.pages[0]?.total ?? 0);
const replies = computed(() => flattenCommentPages(repliesQuery.data.value?.pages ?? []));

function resetReportState(): void {
  reportTarget.value = null;
  reportPreset.value = null;
  reportOther.value = "";
  reportMessage.value = null;
}

// 切帖或切号：递增上下文世代并清空全部本地上下文；在途请求的迟到响应由世代守卫丢弃。
watch(
  [() => props.postId, () => authSession.token],
  () => {
    contextGeneration += 1;
    content.value = "";
    replyTo.value = null;
    expandedRootId.value = null;
    errorMessage.value = null;
    resetReportState();
    createPending.value = null;
    deletePending.value = null;
    likePending.value = null;
    reportPending.value = null;
  },
  { flush: "sync" },
);

function openLogin(notice: string): boolean {
  if (authSession.token) return false;
  authSession.openAuthDialog("login", notice);
  return true;
}

async function submit(): Promise<void> {
  errorMessage.value = null;
  if (openLogin("登录后即可评论")) return;
  const text = content.value.trim();
  if (text.length === 0) return;
  const targetRootId = replyTo.value?.rootId ?? null;
  const pending = { generation: contextGeneration, token: Symbol("create") };
  createPending.value = pending;
  try {
    await createMutation.mutateAsync({ parentId: replyTo.value?.commentId, content: text });
    if (pending.generation !== contextGeneration) return;
    content.value = "";
    replyTo.value = null;
    expandedRootId.value = targetRootId;
  } catch (error) {
    if (pending.generation !== contextGeneration) return;
    if (isApiError(error) && (error.code === 20001 || error.code === 20006)) return;
    if (isApiError(error) && error.code === 40003) {
      errorMessage.value = "该评论不可回复或已被删除";
      return;
    }
    errorMessage.value = isApiError(error) ? error.message : "评论失败，请稍后重试";
  } finally {
    if (createPending.value?.token === pending.token) createPending.value = null;
  }
}

async function remove(commentId: string): Promise<void> {
  errorMessage.value = null;
  const pending = { generation: contextGeneration, token: Symbol("delete"), commentId };
  deletePending.value = pending;
  try {
    await deleteMutation.mutateAsync(commentId);
  } catch (error) {
    if (pending.generation !== contextGeneration) return;
    if (isApiError(error) && (error.code === 20001 || error.code === 20006)) return;
    errorMessage.value = isApiError(error) ? error.message : "删除失败，请稍后重试";
  } finally {
    if (deletePending.value?.token === pending.token) deletePending.value = null;
  }
}

function startReply(commentId: string, rootId: string, nickname: string): void {
  if (openLogin("登录后即可回复")) return;
  replyTo.value = { commentId, rootId, nickname };
}

function toggleReplies(rootId: string): void {
  expandedRootId.value = expandedRootId.value === rootId ? null : rootId;
}

function changeSort(next: CommentSort): void {
  if (sort.value === next) return;
  sort.value = next;
}

async function toggleCommentLike(comment: { commentId: string; liked?: boolean }): Promise<void> {
  errorMessage.value = null;
  if (openLogin("登录后即可点赞")) return;
  const pending = {
    generation: contextGeneration,
    token: Symbol("like"),
    commentId: comment.commentId,
  };
  likePending.value = pending;
  try {
    await commentLikeMutation.mutateAsync({ commentId: comment.commentId, like: !comment.liked });
  } catch (error) {
    if (pending.generation !== contextGeneration) return;
    if (isApiError(error) && (error.code === 20001 || error.code === 20006)) return;
    errorMessage.value = isApiError(error) ? error.message : "点赞失败，请稍后重试";
  } finally {
    if (likePending.value?.token === pending.token) likePending.value = null;
  }
}

function startReport(commentId: string, nickname: string): void {
  if (openLogin("登录后即可举报")) return;
  reportTarget.value = { commentId, nickname };
  reportPreset.value = null;
  reportOther.value = "";
  reportMessage.value = null;
}

function closeReport(): void {
  reportTarget.value = null;
  reportPreset.value = null;
  reportOther.value = "";
}

async function submitReport(): Promise<void> {
  const target = reportTarget.value;
  const reason = reportResolvedReason.value;
  if (!target || reason.length === 0) return;
  reportMessage.value = null;
  const pending = { generation: contextGeneration, token: Symbol("report") };
  reportPending.value = pending;
  try {
    await commentReportMutation.mutateAsync({ commentId: target.commentId, reason });
    if (pending.generation !== contextGeneration) return;
    // 成功提示在表单外展示，折叠表单后仍能看到回执。
    reportMessage.value = "已收到举报，管理员会尽快处理";
    closeReport();
  } catch (error) {
    if (pending.generation !== contextGeneration) return;
    if (isApiError(error) && error.code === 40004) {
      reportMessage.value = "不能举报自己的评论";
      return;
    }
    reportMessage.value = isApiError(error) ? error.message : "举报失败，请稍后重试";
  } finally {
    if (reportPending.value?.token === pending.token) reportPending.value = null;
  }
}

function loadMoreComments(): void {
  if (commentsQuery.hasNextPage.value && !commentsQuery.isFetchingNextPage.value) {
    void commentsQuery.fetchNextPage();
  }
}

function loadMoreReplies(): void {
  if (repliesQuery.hasNextPage.value && !repliesQuery.isFetchingNextPage.value) {
    void repliesQuery.fetchNextPage();
  }
}
</script>

<template>
  <section class="flex flex-col gap-3" data-testid="comment-panel">
    <div class="flex items-center gap-3">
      <h2 class="text-sm font-semibold text-foreground">评论 {{ total }}</h2>
      <div class="ml-auto flex items-center gap-1 text-xs" role="group" aria-label="评论排序">
        <button
          type="button"
          class="rounded px-2 py-0.5"
          :class="
            sort === 'LATEST' ? 'bg-muted font-medium text-foreground' : 'text-muted-foreground'
          "
          :aria-pressed="sort === 'LATEST'"
          @click="changeSort('LATEST')"
        >
          最新
        </button>
        <button
          type="button"
          class="rounded px-2 py-0.5"
          :class="sort === 'HOT' ? 'bg-muted font-medium text-foreground' : 'text-muted-foreground'"
          :aria-pressed="sort === 'HOT'"
          @click="changeSort('HOT')"
        >
          最热
        </button>
      </div>
    </div>

    <p
      v-if="commentsQuery.isPending.value && items.length === 0"
      class="text-xs text-muted-foreground"
    >
      评论加载中…
    </p>
    <div
      v-else-if="commentsQuery.isError.value && items.length === 0"
      class="flex items-center gap-3 text-xs text-destructive"
      role="alert"
    >
      <p>评论加载失败，请稍后重试</p>
      <Button type="button" variant="outline" size="sm" @click="commentsQuery.refetch()">
        重新加载评论
      </Button>
    </div>
    <div v-else-if="items.length === 0" class="text-xs text-muted-foreground">
      还没有评论，来说两句
    </div>

    <article
      v-for="comment in items"
      :key="comment.commentId"
      class="flex flex-col gap-1 border-b border-border pb-2 last:border-b-0"
      data-testid="comment-item"
    >
      <div class="flex items-center gap-2 text-xs text-muted-foreground">
        <span class="font-medium text-foreground">{{ comment.nickname }}</span>
        <span>{{ comment.createdAt.slice(0, 10) }}</span>
      </div>
      <p class="text-sm text-foreground/90">
        <span v-if="comment.replyToNickname" class="text-brand"
          >回复 @{{ comment.replyToNickname }}：</span
        >
        {{ comment.content }}
      </p>
      <div class="flex items-center gap-3 text-xs">
        <button
          type="button"
          class="text-muted-foreground hover:text-foreground"
          :aria-label="`回复 ${comment.nickname}`"
          @click="startReply(comment.commentId, comment.commentId, comment.nickname)"
        >
          回复
        </button>
        <button
          type="button"
          class="inline-flex items-center gap-1"
          :class="comment.liked ? 'text-brand' : 'text-muted-foreground hover:text-foreground'"
          :aria-label="`点赞评论 ${comment.nickname}`"
          :aria-pressed="comment.liked"
          :disabled="likePending?.commentId === comment.commentId"
          @click="toggleCommentLike(comment)"
        >
          {{ comment.liked ? "♥" : "♡" }} {{ comment.likeCount ?? 0 }}
        </button>
        <button
          v-if="isViewerResolved && comment.userId === viewerId"
          type="button"
          class="text-muted-foreground hover:text-destructive"
          :aria-label="`删除 ${comment.nickname} 的评论：${comment.content.slice(0, 20)}`"
          :disabled="deletePending?.commentId === comment.commentId"
          @click="remove(comment.commentId)"
        >
          删除
        </button>
        <button
          v-if="isViewerResolved && comment.userId !== viewerId"
          type="button"
          class="text-muted-foreground hover:text-destructive"
          :aria-label="`举报 ${comment.nickname} 的评论`"
          @click="startReport(comment.commentId, comment.nickname)"
        >
          举报
        </button>
        <button
          v-if="expandedRootId === comment.commentId"
          type="button"
          class="text-muted-foreground hover:text-foreground"
          @click="toggleReplies(comment.commentId)"
        >
          收起回复
        </button>
        <button
          v-else-if="(comment.replyCount ?? 0) > 0"
          type="button"
          class="text-muted-foreground hover:text-foreground"
          :aria-label="`展开 ${comment.replyCount} 条回复`"
          @click="toggleReplies(comment.commentId)"
        >
          展开 {{ comment.replyCount }} 条回复
        </button>
      </div>

      <div
        v-if="reportTarget?.commentId === comment.commentId"
        class="flex flex-col gap-2 rounded-md border border-border p-2"
        data-testid="report-form"
      >
        <p class="text-xs text-muted-foreground">举报 @{{ reportTarget?.nickname }} 的评论</p>
        <div role="radiogroup" aria-label="举报原因" class="flex flex-wrap gap-1.5">
          <button
            v-for="preset in REPORT_PRESETS"
            :key="preset"
            type="button"
            role="radio"
            class="rounded-full border px-2.5 py-0.5 text-xs"
            :class="
              reportPreset === preset
                ? 'border-brand bg-brand/10 text-brand'
                : 'border-border text-muted-foreground hover:text-foreground'
            "
            :aria-checked="reportPreset === preset"
            :aria-pressed="reportPreset === preset"
            @click="reportPreset = preset"
          >
            {{ preset }}
          </button>
        </div>
        <textarea
          v-if="reportPreset === '其他说明'"
          v-model="reportOther"
          rows="2"
          maxlength="200"
          class="w-full rounded-md border border-border bg-background p-1.5 text-xs"
          placeholder="请补充说明举报原因"
          aria-label="举报补充说明"
        />
        <div class="flex items-center gap-2">
          <Button
            type="button"
            size="sm"
            :disabled="reportPending !== null || reportResolvedReason.length === 0"
            @click="submitReport"
          >
            提交举报
          </Button>
          <button type="button" class="text-xs text-muted-foreground" @click="closeReport">
            取消
          </button>
        </div>
      </div>

      <div
        v-if="expandedRootId === comment.commentId || (comment.replies?.length ?? 0) > 0"
        class="flex flex-col gap-2 pl-3"
      >
        <p
          v-if="expandedRootId === comment.commentId && repliesQuery.isPending.value"
          class="text-xs text-muted-foreground"
        >
          回复加载中…
        </p>
        <div
          v-else-if="
            expandedRootId === comment.commentId &&
            repliesQuery.isError.value &&
            replies.length === 0
          "
          class="flex items-center gap-2 text-xs text-destructive"
          role="alert"
        >
          <p>回复加载失败</p>
          <Button type="button" variant="outline" size="sm" @click="repliesQuery.refetch()">
            重试
          </Button>
        </div>

        <div
          v-for="reply in expandedRootId === comment.commentId ? replies : (comment.replies ?? [])"
          :key="`${expandedRootId === comment.commentId ? 'full' : 'preview'}-${reply.commentId}`"
          class="text-xs text-muted-foreground"
        >
          <div class="flex items-center gap-2">
            <span class="text-foreground">{{ reply.nickname }}</span>
            <span>{{ reply.createdAt.slice(0, 10) }}</span>
          </div>
          <p class="mt-0.5">
            <span v-if="reply.replyToNickname" class="text-brand"
              >回复 @{{ reply.replyToNickname }}</span
            >
            {{ reply.content }}
          </p>
          <div class="mt-1 flex items-center gap-3">
            <button
              type="button"
              class="hover:text-foreground"
              :aria-label="`回复 ${reply.nickname}`"
              @click="startReply(reply.commentId, comment.commentId, reply.nickname)"
            >
              回复
            </button>
            <button
              type="button"
              class="inline-flex items-center gap-1"
              :class="reply.liked ? 'text-brand' : 'hover:text-foreground'"
              :aria-label="`点赞评论 ${reply.nickname}`"
              :aria-pressed="reply.liked"
              :disabled="likePending?.commentId === reply.commentId"
              @click="toggleCommentLike(reply)"
            >
              {{ reply.liked ? "♥" : "♡" }} {{ reply.likeCount ?? 0 }}
            </button>
            <button
              v-if="isViewerResolved && reply.userId === viewerId"
              type="button"
              class="hover:text-destructive"
              :aria-label="`删除 ${reply.nickname} 的回复：${reply.content.slice(0, 20)}`"
              :disabled="deletePending?.commentId === reply.commentId"
              @click="remove(reply.commentId)"
            >
              删除
            </button>
            <button
              v-if="isViewerResolved && reply.userId !== viewerId"
              type="button"
              class="hover:text-destructive"
              :aria-label="`举报 ${reply.nickname} 的评论`"
              @click="startReport(reply.commentId, reply.nickname)"
            >
              举报
            </button>
          </div>
          <div
            v-if="reportTarget?.commentId === reply.commentId"
            class="mt-1 flex flex-col gap-2 rounded-md border border-border p-2"
            data-testid="report-form"
          >
            <p class="text-xs text-muted-foreground">举报 @{{ reportTarget?.nickname }} 的回复</p>
            <div role="radiogroup" aria-label="举报原因" class="flex flex-wrap gap-1.5">
              <button
                v-for="preset in REPORT_PRESETS"
                :key="`reply-${preset}`"
                type="button"
                role="radio"
                class="rounded-full border px-2.5 py-0.5 text-xs"
                :class="
                  reportPreset === preset
                    ? 'border-brand bg-brand/10 text-brand'
                    : 'border-border text-muted-foreground hover:text-foreground'
                "
                :aria-checked="reportPreset === preset"
                :aria-pressed="reportPreset === preset"
                @click="reportPreset = preset"
              >
                {{ preset }}
              </button>
            </div>
            <textarea
              v-if="reportPreset === '其他说明'"
              v-model="reportOther"
              rows="2"
              maxlength="200"
              class="w-full rounded-md border border-border bg-background p-1.5 text-xs"
              placeholder="请补充说明举报原因"
              aria-label="举报补充说明"
            />
            <div class="flex items-center gap-2">
              <Button
                type="button"
                size="sm"
                :disabled="reportPending !== null || reportResolvedReason.length === 0"
                @click="submitReport"
              >
                提交举报
              </Button>
              <button type="button" class="text-xs text-muted-foreground" @click="closeReport">
                取消
              </button>
            </div>
          </div>
        </div>

        <template v-if="expandedRootId === comment.commentId">
          <div
            v-if="repliesQuery.isFetchNextPageError.value"
            class="flex items-center gap-2 text-xs text-destructive"
            role="alert"
          >
            <p>加载更多回复失败</p>
            <Button type="button" variant="outline" size="sm" @click="loadMoreReplies">
              重试加载回复
            </Button>
          </div>
          <Button
            v-else-if="repliesQuery.hasNextPage.value"
            type="button"
            variant="ghost"
            size="sm"
            class="self-start px-0"
            :disabled="repliesQuery.isFetchingNextPage.value"
            @click="loadMoreReplies"
          >
            {{ repliesQuery.isFetchingNextPage.value ? "加载中…" : "展开更多回复" }}
          </Button>
        </template>
      </div>
    </article>

    <div
      v-if="commentsQuery.isFetchNextPageError.value"
      class="flex items-center gap-2 text-xs text-destructive"
      role="alert"
    >
      <p>加载更多评论失败</p>
      <Button type="button" variant="outline" size="sm" @click="loadMoreComments">
        重试加载评论
      </Button>
    </div>
    <Button
      v-else-if="commentsQuery.hasNextPage.value"
      type="button"
      variant="outline"
      size="sm"
      class="self-start"
      :disabled="commentsQuery.isFetchingNextPage.value"
      @click="loadMoreComments"
    >
      {{ commentsQuery.isFetchingNextPage.value ? "加载中…" : "加载更多评论" }}
    </Button>

    <p
      v-if="reportMessage"
      role="status"
      data-testid="report-feedback"
      class="text-xs"
      :class="reportMessage.startsWith('已收到') ? 'text-muted-foreground' : 'text-destructive'"
    >
      {{ reportMessage }}
    </p>

    <div class="flex flex-col gap-2">
      <p v-if="replyTo" class="text-xs text-muted-foreground">
        正在回复 @{{ replyTo.nickname }}
        <button type="button" class="ml-2 text-brand" @click="replyTo = null">取消</button>
      </p>
      <textarea
        v-model="content"
        rows="3"
        maxlength="500"
        class="w-full rounded-md border border-border bg-background p-2 text-sm"
        :placeholder="replyTo ? `回复 @${replyTo.nickname}` : '写下你的评论…'"
        aria-label="评论内容"
      />
      <div class="flex items-center gap-2">
        <Button type="button" size="sm" :disabled="createPending !== null" @click="submit">
          {{ createPending ? "提交中…" : "发布" }}
        </Button>
        <p v-if="errorMessage" role="alert" class="text-xs text-destructive">{{ errorMessage }}</p>
      </div>
    </div>
  </section>
</template>
