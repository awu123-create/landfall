<script setup lang="ts">
import { isApiError } from "@landfall/shared";
import { Button } from "@landfall/ui";
import { computed, ref } from "vue";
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
const page = ref(1);
const content = ref("");
const replyTo = ref<{ commentId: string; nickname: string } | null>(null);
const expandedRootId = ref<string | null>(null);
const errorMessage = ref<string | null>(null);

const commentsQuery = useCommentsQuery(() => props.postId, page);
const repliesQuery = useRepliesQuery(
  () => props.postId,
  () => expandedRootId.value ?? "",
);
const createMutation = useCreateCommentMutation(() => props.postId);
const deleteMutation = useDeleteCommentMutation(() => props.postId);

const viewerId = computed(() => currentUserQuery.data.value?.userId ?? null);
const items = computed(() => commentsQuery.data.value?.items ?? []);
const total = computed(() => commentsQuery.data.value?.total ?? 0);
const replies = computed(() => repliesQuery.data.value?.items ?? []);

function openLogin(notice: string): boolean {
  if (authSession.token) {
    return false;
  }
  authSession.openAuthDialog("login", notice);
  return true;
}

async function submit(): Promise<void> {
  errorMessage.value = null;
  if (openLogin("登录后即可评论")) {
    return;
  }
  const text = content.value.trim();
  if (text.length === 0) {
    return;
  }
  try {
    await createMutation.mutateAsync({ parentId: replyTo.value?.commentId, content: text });
    content.value = "";
    replyTo.value = null;
    expandedRootId.value = null;
  } catch (error) {
    if (isApiError(error) && (error.code === 20001 || error.code === 20006)) {
      authSession.openAuthDialog("login", error.message);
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
    errorMessage.value = isApiError(error) ? error.message : "删除失败，请稍后重试";
  }
}

function startReply(commentId: string, nickname: string): void {
  if (openLogin("登录后即可回复")) {
    return;
  }
  replyTo.value = { commentId, nickname };
}

function toggleReplies(rootId: string): void {
  expandedRootId.value = expandedRootId.value === rootId ? null : rootId;
}
</script>

<template>
  <section class="flex flex-col gap-3" data-testid="comment-panel">
    <h2 class="text-sm font-semibold text-foreground">评论 {{ total }}</h2>

    <div v-if="items.length === 0" class="text-xs text-muted-foreground">还没有评论，来说两句</div>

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
          @click="startReply(comment.commentId, comment.nickname)"
        >
          回复
        </button>
        <button
          v-if="comment.userId === viewerId"
          type="button"
          class="text-muted-foreground hover:text-destructive"
          :aria-label="`删除我的评论`"
          @click="remove(comment.commentId)"
        >
          删除
        </button>
        <button
          v-if="(comment.replyCount ?? 0) > 0"
          type="button"
          class="text-muted-foreground hover:text-foreground"
          :aria-label="`展开 ${comment.replyCount} 条回复`"
          @click="toggleReplies(comment.commentId)"
        >
          展开 {{ comment.replyCount }} 条回复
        </button>
      </div>

      <div v-if="comment.replies && comment.replies.length > 0" class="pl-3">
        <p
          v-for="reply in comment.replies"
          :key="reply.commentId"
          class="text-xs text-muted-foreground"
        >
          <span class="text-foreground">{{ reply.nickname }}</span>
          <span v-if="reply.replyToNickname" class="text-brand">
            回复 @{{ reply.replyToNickname }}</span
          >
          ：{{ reply.content }}
        </p>
      </div>

      <div v-if="expandedRootId === comment.commentId" class="pl-3">
        <p v-for="reply in replies" :key="reply.commentId" class="text-xs text-muted-foreground">
          <span class="text-foreground">{{ reply.nickname }}</span>
          <span v-if="reply.replyToNickname" class="text-brand">
            回复 @{{ reply.replyToNickname }}</span
          >
          ：{{ reply.content }}
        </p>
      </div>
    </article>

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
