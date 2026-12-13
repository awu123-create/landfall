<script setup lang="ts">
import { isApiError } from "@landfall/shared";
import { Button } from "@landfall/ui";
import { computed, ref } from "vue";
import { useRouter } from "vue-router";
import { MyPostList, flattenPostPages, useMyPostsQuery, type MyPostItem } from "@/features/feed";
import { useDeletePostMutation } from "@/features/post-editor";
import { AppShell } from "@/layouts";
import { useAuthSessionStore } from "@/stores/auth-session";

const router = useRouter();
const authSession = useAuthSessionStore();
const isLoggedIn = computed(() => Boolean(authSession.token));
const myPostsQuery = useMyPostsQuery();
const posts = computed<MyPostItem[]>(() => flattenPostPages(myPostsQuery.data.value?.pages ?? []));
const total = computed(() => myPostsQuery.data.value?.pages[0]?.total ?? 0);
const deleteMutation = useDeletePostMutation();
const deleteError = ref<string | null>(null);

function openPost(postId: string): void {
  void router.push({ name: "post-detail", params: { postId } });
}

function editPost(postId: string): void {
  void router.push({ name: "post-edit", params: { postId } });
}

function loadMore(): void {
  if (myPostsQuery.hasNextPage.value && !myPostsQuery.isFetchingNextPage.value) {
    void myPostsQuery.fetchNextPage();
  }
}

async function deletePost(postId: string): Promise<void> {
  deleteError.value = null;
  const title = posts.value.find((post) => post.postId === postId)?.title ?? "该作品";
  if (!window.confirm(`确定删除「${title}」吗？删除后其他人将无法查看。`)) return;
  try {
    await deleteMutation.mutateAsync(postId);
    await myPostsQuery.refetch();
  } catch (error) {
    if (isApiError(error) && (error.code === 20001 || error.code === 20006)) return;
    deleteError.value = isApiError(error) ? error.message : "删除失败，请稍后重试";
  }
}
</script>

<template>
  <AppShell>
    <div class="mx-auto max-w-3xl px-3 py-4 lg:px-6 lg:py-6">
      <div class="mb-4 flex items-baseline gap-3">
        <h1 class="text-base font-semibold text-foreground">我的作品</h1>
        <p v-if="isLoggedIn" class="text-xs text-muted-foreground">
          按发布时间倒序 · 共 {{ total }} 篇
        </p>
      </div>

      <div
        v-if="!isLoggedIn"
        class="flex flex-col items-center gap-3 rounded-card bg-card py-16 text-center shadow-card"
      >
        <p class="text-sm text-muted-foreground">登录后即可查看和管理你的作品</p>
        <Button
          type="button"
          @click="authSession.openAuthDialog('login', '登录后即可查看我的作品')"
        >
          登录 / 注册
        </Button>
      </div>

      <template v-else>
        <p v-if="deleteError" role="alert" class="mb-3 text-sm text-destructive">
          {{ deleteError }}
        </p>

        <MyPostList
          :posts="posts"
          :is-loading="myPostsQuery.isPending.value"
          :is-error="myPostsQuery.isError.value"
          :has-more="myPostsQuery.hasNextPage.value"
          :is-fetching-more="myPostsQuery.isFetchingNextPage.value"
          :is-load-more-error="myPostsQuery.isFetchNextPageError.value"
          @select="openPost"
          @retry="myPostsQuery.refetch()"
          @load-more="loadMore"
          @edit="editPost"
          @delete="deletePost"
        />
      </template>
    </div>
  </AppShell>
</template>
