<script setup lang="ts">
import { computed } from "vue";
import { RouterLink, useRouter } from "vue-router";
import {
  WaterfallGrid,
  useDiscoverQuery,
  useOpenAuthorProfile,
  type PostCardItem,
} from "@/features/feed";
import { AppShell } from "@/layouts";

const router = useRouter();
const openAuthorProfile = useOpenAuthorProfile();
const feedQuery = useDiscoverQuery();
const posts = computed<PostCardItem[]>(() => feedQuery.data.value ?? []);

function openPost(postId: string): void {
  void router.push({ name: "post-detail", params: { postId } });
}
</script>

<template>
  <AppShell>
    <div class="mx-auto max-w-[1600px] px-3 py-4 lg:px-6 lg:py-6">
      <div class="mb-4 flex items-baseline gap-3">
        <h1 class="text-base font-semibold text-foreground">发现</h1>
        <p class="text-xs text-muted-foreground">按最新排序</p>
        <RouterLink to="/search" class="ml-auto text-xs text-brand hover:underline"
          >搜索</RouterLink
        >
      </div>

      <WaterfallGrid
        :posts="posts"
        :is-loading="feedQuery.isPending.value"
        :is-error="feedQuery.isError.value"
        empty-title="还没有作品"
        @select="openPost"
        @author="openAuthorProfile"
        @retry="feedQuery.refetch()"
      />
    </div>
  </AppShell>
</template>
