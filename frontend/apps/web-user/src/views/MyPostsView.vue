<script setup lang="ts">
import { isApiError } from "@landfall/shared";
import { computed, ref } from "vue";
import { useRouter } from "vue-router";
import { MyPostList, useMyPostsQuery, type MyPostItem } from "@/features/feed";
import { useDeletePostMutation } from "@/features/post-editor";
import { AppShell } from "@/layouts";

const router = useRouter();
const myPostsQuery = useMyPostsQuery();
const posts = computed<MyPostItem[]>(() => myPostsQuery.data.value ?? []);
const deleteMutation = useDeletePostMutation();
const deleteError = ref<string | null>(null);

function openPost(postId: string): void {
  void router.push({ name: "post-detail", params: { postId } });
}

function editPost(postId: string): void {
  void router.push({ name: "post-edit", params: { postId } });
}

async function deletePost(postId: string): Promise<void> {
  deleteError.value = null;
  const title = posts.value.find((post) => post.postId === postId)?.title ?? "该作品";
  if (!window.confirm(`确定删除「${title}」吗？删除后其他人将无法查看。`)) return;
  try {
    await deleteMutation.mutateAsync(postId);
    await myPostsQuery.refetch();
  } catch (error) {
    deleteError.value = isApiError(error) ? error.message : "删除失败，请稍后重试";
  }
}
</script>

<template>
  <AppShell>
    <div class="mx-auto max-w-3xl px-3 py-4 lg:px-6 lg:py-6">
      <div class="mb-4 flex items-baseline gap-3">
        <h1 class="text-base font-semibold text-foreground">我的作品</h1>
        <p class="text-xs text-muted-foreground">按发布时间倒序 · 共 {{ posts.length }} 篇</p>
      </div>

      <p v-if="deleteError" role="alert" class="mb-3 text-sm text-destructive">
        {{ deleteError }}
      </p>

      <MyPostList
        :posts="posts"
        :is-loading="myPostsQuery.isPending.value"
        :is-error="myPostsQuery.isError.value"
        @select="openPost"
        @retry="myPostsQuery.refetch()"
        @edit="editPost"
        @delete="deletePost"
      />
    </div>
  </AppShell>
</template>
