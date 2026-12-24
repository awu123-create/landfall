<script setup lang="ts">
import { isApiError, type CommentItemResp, type PageResultCommentItemResp } from "@landfall/shared";
import { Avatar, AvatarFallback, AvatarImage, Button } from "@landfall/ui";
import { Heart, MessageCircle, User } from "@lucide/vue";
import { computed, nextTick, ref, watch } from "vue";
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
const composerRef = ref<HTMLTextAreaElement | null>(null);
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
const composerAvatarUrl = computed(() => currentUserQuery.data.value?.avatarUrl ?? undefined);
const composerInitial = computed(() => currentUserQuery.data.value?.nickname?.slice(0, 1) ?? "");

function repliesOf(comment: CommentItemResp): CommentItemResp[] {
  // 收起即完全隐藏二级回复（不回退展示列表自带的预览），展开后才展示拉取的回复列表。
  return expandedRootId.value === comment.commentId ? replies.value : [];
}

function hasThread(comment: CommentItemResp): boolean {
  return expandedRootId.value === comment.commentId;
}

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
  void nextTick(() => {
    composerRef.value?.focus();
    composerRef.value?.scrollIntoView({ behavior: "smooth", block: "center" });
  });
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
  <section class="flex flex-col" data-testid="comment-panel">
    <!-- 推特式发布框：左侧头像 + 右侧输入区 + 右下角胶囊按钮 -->
    <div class="flex items-start gap-3 border-b border-border pb-4">
      <Avatar class="size-10 shrink-0">
        <AvatarImage v-if="composerAvatarUrl" :src="composerAvatarUrl" alt="我的头像" />
        <AvatarFallback>
          <span v-if="composerInitial">{{ composerInitial }}</span>
          <User v-else class="size-4 text-muted-foreground" aria-hidden="true" />
        </AvatarFallback>
      </Avatar>

      <div class="flex min-w-0 flex-1 flex-col gap-2">
        <p v-if="replyTo" class="text-xs text-muted-foreground">
          正在回复 @{{ replyTo.nickname }}
          <button
            type="button"
            class="ml-2 font-medium text-foreground hover:underline"
            @click="replyTo = null"
          >
            取消
          </button>
        </p>
        <textarea
          ref="composerRef"
          v-model="content"
          rows="2"
          maxlength="500"
          class="min-h-16 w-full resize-y rounded-xl border border-border/70 bg-transparent px-3 py-2.5 text-base leading-6 text-foreground placeholder:text-muted-foreground focus:border-foreground focus:outline-none"
          :placeholder="replyTo ? `回复 @${replyTo.nickname}` : '写下你的评论…'"
          aria-label="评论内容"
        />
        <div class="flex items-center justify-end gap-3">
          <p v-if="errorMessage" role="alert" class="mr-auto text-xs text-destructive">
            {{ errorMessage }}
          </p>
          <Button
            type="button"
            class="h-9 rounded-full px-5 text-sm"
            :disabled="createPending !== null"
            @click="submit"
          >
            {{ createPending ? "提交中…" : "发布" }}
          </Button>
        </div>
      </div>
    </div>

    <div class="flex items-center justify-between gap-3 border-b border-border/60 py-3">
      <h2 class="text-sm font-semibold text-foreground">评论 {{ total }}</h2>
      <div class="flex items-center gap-3 text-xs" role="group" aria-label="评论排序">
        <button
          type="button"
          :class="
            sort === 'LATEST'
              ? 'font-semibold text-foreground'
              : 'text-muted-foreground hover:text-foreground'
          "
          :aria-pressed="sort === 'LATEST'"
          @click="changeSort('LATEST')"
        >
          最新
        </button>
        <button
          type="button"
          :class="
            sort === 'HOT'
              ? 'font-semibold text-foreground'
              : 'text-muted-foreground hover:text-foreground'
          "
          :aria-pressed="sort === 'HOT'"
          @click="changeSort('HOT')"
        >
          最热
        </button>
      </div>
    </div>

    <p
      v-if="commentsQuery.isPending.value && items.length === 0"
      class="py-6 text-sm text-muted-foreground"
    >
      评论加载中…
    </p>
    <div
      v-else-if="commentsQuery.isError.value && items.length === 0"
      class="flex items-center gap-3 py-6 text-sm text-destructive"
      role="alert"
    >
      <p>评论加载失败，请稍后重试</p>
      <Button type="button" variant="outline" size="sm" @click="commentsQuery.refetch()">
        重新加载评论
      </Button>
    </div>
    <div v-else-if="items.length === 0" class="py-6 text-sm text-muted-foreground">
      还没有评论，来说两句
    </div>

    <!-- 推特式一级评论 + 串线二级回复 -->
    <article
      v-for="comment in items"
      :key="comment.commentId"
      class="border-b border-border py-4 last:border-b-0"
      data-testid="comment-item"
    >
      <div class="flex items-start gap-3">
        <div class="flex w-10 shrink-0 flex-col items-center self-stretch">
          <Avatar class="size-10 shrink-0">
            <AvatarImage
              v-if="comment.avatarUrl"
              :src="comment.avatarUrl"
              :alt="`${comment.nickname}的头像`"
            />
            <AvatarFallback class="text-sm">{{ comment.nickname.slice(0, 1) }}</AvatarFallback>
          </Avatar>
          <div v-if="hasThread(comment)" class="mt-2 w-px flex-1 bg-border" />
        </div>

        <div class="min-w-0 flex-1">
          <div class="flex flex-wrap items-baseline gap-x-2 gap-y-0.5">
            <span class="text-[15px] font-semibold text-foreground">{{ comment.nickname }}</span>
            <span class="text-xs text-muted-foreground"
              >· {{ comment.createdAt.slice(0, 10) }}</span
            >
          </div>
          <p class="mt-1 whitespace-pre-line text-[15px] leading-6 text-foreground">
            <span v-if="comment.replyToNickname" class="mr-1 font-medium text-muted-foreground"
              >回复 @{{ comment.replyToNickname }} </span
            >{{ comment.content }}
          </p>

          <div class="mt-2 flex flex-wrap items-center gap-3 text-muted-foreground sm:gap-5">
            <button
              type="button"
              class="inline-flex items-center gap-1.5 rounded-full px-1.5 py-1 text-xs transition-colors hover:bg-muted hover:text-foreground"
              :aria-label="`回复 ${comment.nickname}`"
              @click="startReply(comment.commentId, comment.commentId, comment.nickname)"
            >
              <MessageCircle class="size-4" aria-hidden="true" />
              <span v-if="comment.replyCount" class="tabular-nums">{{ comment.replyCount }}</span>
            </button>
            <button
              type="button"
              class="inline-flex items-center gap-1.5 rounded-full px-1.5 py-1 text-xs transition-colors disabled:opacity-50"
              :class="
                comment.liked
                  ? 'text-foreground'
                  : 'text-muted-foreground hover:bg-muted hover:text-foreground'
              "
              :aria-label="`点赞评论 ${comment.nickname}`"
              :aria-pressed="comment.liked"
              :disabled="likePending?.commentId === comment.commentId"
              @click="toggleCommentLike(comment)"
            >
              <Heart class="size-4" :class="{ 'fill-current': comment.liked }" aria-hidden="true" />
              <span class="tabular-nums">{{ comment.likeCount ?? 0 }}</span>
            </button>

            <div class="ml-auto flex items-center gap-3 text-xs">
              <button
                v-if="isViewerResolved && comment.userId === viewerId"
                type="button"
                class="text-muted-foreground hover:text-destructive disabled:opacity-50"
                :aria-label="`删除 ${comment.nickname} 的评论：${comment.content.slice(0, 20)}`"
                :disabled="deletePending?.commentId === comment.commentId"
                @click="remove(comment.commentId)"
              >
                删除
              </button>
              <button
                v-if="isViewerResolved && comment.userId !== viewerId"
                type="button"
                class="text-muted-foreground hover:text-foreground"
                :aria-label="`举报 ${comment.nickname} 的评论`"
                @click="startReport(comment.commentId, comment.nickname)"
              >
                举报
              </button>
            </div>
          </div>

          <div
            v-if="reportTarget?.commentId === comment.commentId"
            class="mt-3 flex flex-col gap-2 rounded-xl border border-border bg-muted/30 p-3"
            data-testid="report-form"
          >
            <p class="text-xs text-muted-foreground">举报 @{{ reportTarget?.nickname }} 的评论</p>
            <div role="radiogroup" aria-label="举报原因" class="flex flex-wrap gap-1.5">
              <button
                v-for="preset in REPORT_PRESETS"
                :key="`root-${preset}`"
                type="button"
                role="radio"
                class="rounded-full border px-2.5 py-0.5 text-xs"
                :class="
                  reportPreset === preset
                    ? 'border-primary bg-muted font-medium text-foreground'
                    : 'border-border bg-background text-muted-foreground hover:text-foreground'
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
              class="w-full rounded-lg border border-border bg-background p-2 text-sm"
              placeholder="请补充说明举报原因"
              aria-label="举报补充说明"
            />
            <div class="flex items-center gap-2">
              <Button
                type="button"
                size="sm"
                class="rounded-full"
                :disabled="reportPending !== null || reportResolvedReason.length === 0"
                @click="submitReport"
              >
                提交举报
              </Button>
              <button
                type="button"
                class="text-xs text-muted-foreground hover:text-foreground"
                @click="closeReport"
              >
                取消
              </button>
            </div>
          </div>
        </div>
      </div>

      <div v-if="hasThread(comment)" class="mt-1 flex flex-col">
        <p
          v-if="expandedRootId === comment.commentId && repliesQuery.isPending.value"
          class="ml-[52px] py-2 text-xs text-muted-foreground"
        >
          回复加载中…
        </p>
        <div
          v-else-if="
            expandedRootId === comment.commentId &&
            repliesQuery.isError.value &&
            replies.length === 0
          "
          class="ml-[52px] flex items-center gap-2 py-2 text-xs text-destructive"
          role="alert"
        >
          <p>回复加载失败</p>
          <Button type="button" variant="outline" size="sm" @click="repliesQuery.refetch()">
            重试
          </Button>
        </div>

        <div
          v-for="(reply, replyIndex) in repliesOf(comment)"
          :key="`${expandedRootId === comment.commentId ? 'full' : 'preview'}-${reply.commentId}`"
          class="flex items-start gap-3"
        >
          <div class="flex w-10 shrink-0 flex-col items-center self-stretch">
            <Avatar class="size-10 shrink-0">
              <AvatarImage
                v-if="reply.avatarUrl"
                :src="reply.avatarUrl"
                :alt="`${reply.nickname}的头像`"
              />
              <AvatarFallback class="text-sm">{{ reply.nickname.slice(0, 1) }}</AvatarFallback>
            </Avatar>
            <div
              v-if="replyIndex < repliesOf(comment).length - 1"
              class="mt-2 w-px flex-1 bg-border"
            />
          </div>

          <div class="min-w-0 flex-1 pb-3 last:pb-0">
            <div class="flex flex-wrap items-baseline gap-x-2 gap-y-0.5">
              <span class="text-sm font-semibold text-foreground">{{ reply.nickname }}</span>
              <span class="text-xs text-muted-foreground"
                >· {{ reply.createdAt.slice(0, 10) }}</span
              >
            </div>
            <p class="mt-0.5 text-sm leading-6 text-foreground">
              <span v-if="reply.replyToNickname" class="mr-1 font-medium text-muted-foreground"
                >回复 @{{ reply.replyToNickname }} </span
              >{{ reply.content }}
            </p>
            <div class="mt-1.5 flex flex-wrap items-center gap-3 text-muted-foreground sm:gap-5">
              <button
                type="button"
                class="inline-flex items-center gap-1.5 rounded-full px-1.5 py-1 text-xs transition-colors hover:bg-muted hover:text-foreground"
                :aria-label="`回复 ${reply.nickname}`"
                @click="startReply(reply.commentId, comment.commentId, reply.nickname)"
              >
                <MessageCircle class="size-4" aria-hidden="true" />
              </button>
              <button
                type="button"
                class="inline-flex items-center gap-1.5 rounded-full px-1.5 py-1 text-xs transition-colors disabled:opacity-50"
                :class="
                  reply.liked
                    ? 'text-foreground'
                    : 'text-muted-foreground hover:bg-muted hover:text-foreground'
                "
                :aria-label="`点赞评论 ${reply.nickname}`"
                :aria-pressed="reply.liked"
                :disabled="likePending?.commentId === reply.commentId"
                @click="toggleCommentLike(reply)"
              >
                <Heart class="size-4" :class="{ 'fill-current': reply.liked }" aria-hidden="true" />
                <span class="tabular-nums">{{ reply.likeCount ?? 0 }}</span>
              </button>

              <div class="ml-auto flex items-center gap-3 text-xs">
                <button
                  v-if="isViewerResolved && reply.userId === viewerId"
                  type="button"
                  class="text-muted-foreground hover:text-destructive disabled:opacity-50"
                  :aria-label="`删除 ${reply.nickname} 的回复：${reply.content.slice(0, 20)}`"
                  :disabled="deletePending?.commentId === reply.commentId"
                  @click="remove(reply.commentId)"
                >
                  删除
                </button>
                <button
                  v-if="isViewerResolved && reply.userId !== viewerId"
                  type="button"
                  class="text-muted-foreground hover:text-foreground"
                  :aria-label="`举报 ${reply.nickname} 的评论`"
                  @click="startReport(reply.commentId, reply.nickname)"
                >
                  举报
                </button>
              </div>
            </div>

            <div
              v-if="reportTarget?.commentId === reply.commentId"
              class="mt-3 flex flex-col gap-2 rounded-xl border border-border bg-muted/30 p-3"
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
                      ? 'border-primary bg-muted font-medium text-foreground'
                      : 'border-border bg-background text-muted-foreground hover:text-foreground'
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
                class="w-full rounded-lg border border-border bg-background p-2 text-sm"
                placeholder="请补充说明举报原因"
                aria-label="举报补充说明"
              />
              <div class="flex items-center gap-2">
                <Button
                  type="button"
                  size="sm"
                  class="rounded-full"
                  :disabled="reportPending !== null || reportResolvedReason.length === 0"
                  @click="submitReport"
                >
                  提交举报
                </Button>
                <button
                  type="button"
                  class="text-xs text-muted-foreground hover:text-foreground"
                  @click="closeReport"
                >
                  取消
                </button>
              </div>
            </div>
          </div>
        </div>

        <div class="ml-[52px] pt-1">
          <div
            v-if="expandedRootId === comment.commentId && repliesQuery.isFetchNextPageError.value"
            class="flex items-center gap-3 text-xs text-destructive"
            role="alert"
          >
            <p>加载更多回复失败</p>
            <Button type="button" variant="outline" size="sm" @click="loadMoreReplies">重试</Button>
          </div>
          <Button
            v-else-if="expandedRootId === comment.commentId && repliesQuery.hasNextPage.value"
            type="button"
            variant="ghost"
            size="sm"
            class="px-0 text-muted-foreground"
            :disabled="repliesQuery.isFetchingNextPage.value"
            @click="loadMoreReplies"
          >
            {{ repliesQuery.isFetchingNextPage.value ? "加载中…" : "展开更多回复" }}
          </Button>
        </div>
      </div>
      <div
        v-if="expandedRootId === comment.commentId || (comment.replyCount ?? 0) > 0"
        class="ml-[52px] mt-1 pb-1"
      >
        <button
          v-if="expandedRootId === comment.commentId"
          type="button"
          class="rounded px-1 py-0.5 text-xs font-medium text-muted-foreground hover:text-foreground"
          @click="toggleReplies(comment.commentId)"
        >
          收起回复
        </button>
        <button
          v-else
          type="button"
          class="rounded px-1 py-0.5 text-xs font-medium text-foreground hover:underline"
          :aria-label="`展开 ${comment.replyCount} 条回复`"
          @click="toggleReplies(comment.commentId)"
        >
          展开 {{ comment.replyCount }} 条回复
        </button>
      </div>
    </article>

    <div
      v-if="commentsQuery.isFetchNextPageError.value"
      class="flex items-center gap-2 py-4 text-sm text-destructive"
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
      variant="ghost"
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
      class="py-2 text-xs"
      :class="reportMessage.startsWith('已收到') ? 'text-muted-foreground' : 'text-destructive'"
    >
      {{ reportMessage }}
    </p>
  </section>
</template>
