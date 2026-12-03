<script setup lang="ts">
import { computed } from "vue";
import { useRouter } from "vue-router";
import { MyPostList, useMyPostsQuery, type MyPostItem } from "@/features/feed";
import { AppShell } from "@/layouts";

const router = useRouter();
const myPostsQuery = useMyPostsQuery();
const posts = computed<MyPostItem[]>(() => myPostsQuery.data.value ?? []);

function openPost(postId: string): void {
  void router.push({ name: "post-detail", params: { postId } });
}
</script>

<template>
  <AppShell>
    <div class="mx-auto max-w-3xl px-3 py-4 lg:px-6 lg:py-6">
      <div class="mb-4 flex items-baseline gap-3">
        <h1 class="text-base font-semibold text-foreground">我的作品</h1>
        <p class="text-xs text-muted-foreground">按发布时间倒序 · 共 {{ posts.length }} 篇</p>
      </div>

      <MyPostList
        :posts="posts"
        :is-loading="myPostsQuery.isPending.value"
        :is-error="myPostsQuery.isError.value"
        @select="openPost"
        @retry="myPostsQuery.refetch()"
      />
    </div>
  </AppShell>
</template>
