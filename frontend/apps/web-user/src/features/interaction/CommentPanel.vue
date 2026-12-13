<script setup lang="ts">
import { isApiError, type PageResultCommentItemResp } from "@landfall/shared";
import { Button } from "@landfall/ui";
import { computed, ref, watch } from "vue";
import { useCurrentUserQuery } from "@/features/auth";
import { useAuthSessionStore } from "@/stores/auth-session";
import {
  useCommentsQuery,
  useCreateCommentMutation,
  useDeleteCommentMutation,
  useRepliesQuery,
} from "./queries";

const props = defineProps<{ postId: string }>();

const authSession = useAuthSessionStore();
const currentUserQuery = useCurrentUserQuery();
const content = ref("");
const replyTo = ref<{ commentId: string; rootId: string; nickname: string } | null>(null);
const expandedRootId = ref<string | null>(null);
const errorMessage = ref<string | null>(null);

const commentsQuery = useCommentsQuery(() => props.postId);
const repliesQuery = useRepliesQuery(
  () => props.postId,
  () => expandedRootId.value ?? "",
);
const createMutation = useCreateCommentMutation(() => props.postId);
const deleteMutation = useDeleteCommentMutation(() => props.postId);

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
const items = computed(() => flattenCommentPages(commentsQuery.data.value?.pages ?? []));
const total = computed(() => commentsQuery.data.value?.pages[0]?.total ?? 0);
const replies = computed(() => flattenCommentPages(repliesQuery.data.value?.pages ?? []));

watch(
  () => props.postId,
  () => {
    content.value = "";
    replyTo.value = null;
    expandedRootId.value = null;
    errorMessage.value = null;
  },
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
  try {
    await createMutation.mutateAsync({ parentId: replyTo.value?.commentId, content: text });
    content.value = "";
    replyTo.value = null;
    expandedRootId.value = targetRootId;
  } catch (error) {
    if (isApiError(error) && (error.code === 20001 || error.code === 20006)) return;
    if (isApiError(error) && error.code === 40003) {
      errorMessage.value = "该评论不可回复或已被删除";
      return;
    }
    errorMessage.value = isApiError(error) ? error.message : "评论失败，请稍后重试";
  }
}

async function remove(commentId: string): Promise<void> {
  errorMessage.value = null;
  try {
    await deleteMutation.mutateAsync(commentId);
  } catch (error) {
    if (isApiError(error) && (error.code === 20001 || error.code === 20006)) return;
    errorMessage.value = isApiError(error) ? error.message : "删除失败，请稍后重试";
  }
}

function startReply(commentId: string, rootId: string, nickname: string): void {
  if (openLogin("登录后即可回复")) return;
  replyTo.value = { commentId, rootId, nickname };
}

function toggleReplies(rootId: string): void {
  expandedRootId.value = expandedRootId.value === rootId ? null : rootId;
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
    <h2 class="text-sm font-semibold text-foreground">评论 {{ total }}</h2>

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
          v-if="comment.userId === viewerId"
          type="button"
          class="text-muted-foreground hover:text-destructive"
          :aria-label="`删除 ${comment.nickname} 的评论：${comment.content.slice(0, 20)}`"
          @click="remove(comment.commentId)"
        >
          删除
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
              v-if="reply.userId === viewerId"
              type="button"
              class="hover:text-destructive"
              :aria-label="`删除 ${reply.nickname} 的回复：${reply.content.slice(0, 20)}`"
              @click="remove(reply.commentId)"
            >
              删除
            </button>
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
        <Button type="button" size="sm" :disabled="createMutation.isPending.value" @click="submit">
          {{ createMutation.isPending.value ? "提交中…" : "发布" }}
        </Button>
        <p v-if="errorMessage" role="alert" class="text-xs text-destructive">{{ errorMessage }}</p>
      </div>
    </div>
  </section>
</template>
