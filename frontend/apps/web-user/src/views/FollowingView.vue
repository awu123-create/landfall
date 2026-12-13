<script setup lang="ts">
import { Button } from "@landfall/ui";
import { computed } from "vue";
import { useRouter } from "vue-router";
import {
  WaterfallGrid,
  flattenPostPages,
  useFollowingFeedQuery,
  useOpenAuthorProfile,
} from "@/features/feed";
import { AppShell } from "@/layouts";
import { useAuthSessionStore } from "@/stores/auth-session";

const router = useRouter();
const authSession = useAuthSessionStore();
const openAuthorProfile = useOpenAuthorProfile();
const isLoggedIn = computed(() => Boolean(authSession.token));
const feedQuery = useFollowingFeedQuery();
const posts = computed(() => flattenPostPages(feedQuery.data.value?.pages ?? []));

function loadMore(): void {
  if (feedQuery.hasNextPage.value && !feedQuery.isFetchingNextPage.value) {
    void feedQuery.fetchNextPage();
  }
}

function openPost(postId: string): void {
  void router.push({ name: "post-detail", params: { postId } });
}

function openLogin(): void {
  authSession.openAuthDialog("login", "登录后即可查看关注的人的动态");
}
</script>

<template>
  <AppShell>
    <div class="mx-auto max-w-[1600px] px-3 py-4 lg:px-6 lg:py-6">
      <div class="mb-4 flex items-baseline gap-3">
        <h1 class="text-base font-semibold text-foreground">关注</h1>
        <p class="text-xs text-muted-foreground">只看你关注的人</p>
      </div>

      <div
        v-if="!isLoggedIn"
        class="flex flex-col items-center gap-3 rounded-card bg-card py-16 text-center shadow-card"
      >
        <p class="text-sm text-muted-foreground">登录后这里会出现你关注的人的作品</p>
        <Button type="button" @click="openLogin">登录 / 注册</Button>
      </div>

      <WaterfallGrid
        v-else
        :posts="posts"
        :is-loading="feedQuery.isPending.value"
        :is-error="feedQuery.isError.value && posts.length === 0"
        :has-more="feedQuery.hasNextPage.value"
        :is-fetching-more="feedQuery.isFetchingNextPage.value"
        :is-load-more-error="feedQuery.isFetchNextPageError.value"
        empty-title="还没有关注任何人，去发现页逛逛吧"
        @select="openPost"
        @author="openAuthorProfile"
        @load-more="loadMore"
        @retry="feedQuery.refetch()"
      />
    </div>
  </AppShell>
</template>
