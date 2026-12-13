<script setup lang="ts">
import { isApiError, type MyCollectedPostRow } from "@landfall/shared";
import { Button, Skeleton } from "@landfall/ui";
import { computed, ref } from "vue";
import { RouterLink, useRouter } from "vue-router";
import { flattenPostPages } from "@/features/feed";
import { useCollectionRemovalMutation, useMyCollectionsQuery } from "@/features/interaction";
import { AppShell } from "@/layouts";
import { useAuthSessionStore } from "@/stores/auth-session";

const router = useRouter();
const authSession = useAuthSessionStore();
const isLoggedIn = computed(() => Boolean(authSession.token));
const collectionsQuery = useMyCollectionsQuery();
const removeMutation = useCollectionRemovalMutation();
const removeError = ref<string | null>(null);
const items = computed(() => flattenPostPages(collectionsQuery.data.value?.pages ?? []));
const total = computed(() => {
  const pages = collectionsQuery.data.value?.pages ?? [];
  return pages.at(-1)?.total ?? pages[0]?.total ?? 0;
});
const hasMore = computed(() => Boolean(collectionsQuery.hasNextPage.value));
const errorMessage = computed(() => {
  const error = collectionsQuery.error.value;
  if (!error || items.value.length > 0) return null;
  return isApiError(error) ? error.message : "收藏加载失败，请检查网络后重试";
});

function openPost(postId: string): void {
  void router.push({ name: "post-detail", params: { postId } });
}

function collectionTitle(item: MyCollectedPostRow): string {
  return item.title || (item.content ? item.content.slice(0, 24) : "无标题作品");
}

function postTypeLabel(raw: string | undefined): string {
  if (raw === undefined) return "作品";
  if (raw === "TEXT") return "纯文";
  if (raw === "IMAGE") return "图文";
  if (raw === "VIDEO") return "视频";
  throw new Error(`未知收藏作品形态：${raw}`);
}

function loadMore(): void {
  if (collectionsQuery.hasNextPage.value && !collectionsQuery.isFetchingNextPage.value) {
    void collectionsQuery.fetchNextPage();
  }
}

async function removeCollection(postId: string): Promise<void> {
  removeError.value = null;
  try {
    await removeMutation.mutateAsync(postId);
  } catch (error) {
    if (isApiError(error) && (error.code === 20001 || error.code === 20006)) return;
    removeError.value = isApiError(error) ? error.message : "取消收藏失败，请稍后重试";
  }
}
</script>

<template>
  <AppShell>
    <section class="mx-auto flex max-w-3xl flex-col gap-4 px-3 py-4 lg:px-6 lg:py-6">
      <header class="flex items-center justify-between">
        <div>
          <h1 class="text-lg font-semibold text-foreground">我的收藏</h1>
          <p v-if="isLoggedIn" class="text-xs text-muted-foreground">共收藏 {{ total }} 篇作品</p>
        </div>
        <Button as-child variant="ghost" size="sm">
          <RouterLink to="/me">返回我的</RouterLink>
        </Button>
      </header>

      <div
        v-if="!isLoggedIn"
        class="flex flex-col items-center gap-3 rounded-card bg-card py-16 text-center shadow-card"
      >
        <p class="text-sm text-muted-foreground">登录后即可查看你收藏的作品</p>
        <Button
          type="button"
          @click="authSession.openAuthDialog('login', '登录后即可查看我的收藏')"
        >
          登录 / 注册
        </Button>
      </div>

      <template v-else>
        <div v-if="collectionsQuery.isPending.value" class="space-y-3" aria-label="收藏加载中">
          <Skeleton v-for="index in 3" :key="index" class="h-24 w-full" />
        </div>

        <div v-else-if="errorMessage" class="flex flex-col items-center gap-3 py-12" role="alert">
          <p class="text-sm text-destructive">{{ errorMessage }}</p>
          <Button type="button" variant="outline" @click="collectionsQuery.refetch()">
            重新加载
          </Button>
        </div>

        <p v-if="removeError" role="alert" class="text-sm text-destructive">{{ removeError }}</p>

        <p
          v-if="!collectionsQuery.isPending.value && !errorMessage && items.length === 0"
          class="rounded-lg border border-dashed border-border p-6 text-center text-sm text-muted-foreground"
          data-testid="collections-empty"
        >
          还没有收藏作品，去发现页看看，点收藏按钮即可加入这里
        </p>

        <ul class="flex flex-col gap-3">
          <li
            v-for="item in items"
            :key="item.postId"
            class="flex items-center gap-3 rounded-lg border border-border p-3"
            :class="{ 'bg-muted/50 text-muted-foreground': !item.available }"
            data-testid="collection-item"
          >
            <button
              v-if="item.available"
              type="button"
              class="min-w-0 flex-1 text-left"
              :aria-label="`打开收藏作品：${collectionTitle(item)}`"
              @click="openPost(item.postId)"
            >
              <p class="text-sm font-medium text-foreground">{{ collectionTitle(item) }}</p>
              <p class="mt-1 line-clamp-2 text-xs text-muted-foreground">{{ item.content }}</p>
              <p class="mt-2 text-xs text-muted-foreground">
                {{ postTypeLabel(item.postType) }} · 赞 {{ item.likeCount ?? 0 }} · 藏
                {{ item.collectCount ?? 0 }} · 评 {{ item.commentCount ?? 0 }}
              </p>
            </button>
            <div v-else class="min-w-0 flex-1 py-3 text-sm" data-testid="collection-unavailable">
              该作品已不可见或已删除
            </div>

            <Button
              type="button"
              variant="outline"
              size="sm"
              class="shrink-0"
              :disabled="removeMutation.isPending.value"
              :aria-label="
                item.available
                  ? `取消收藏：${collectionTitle(item)}`
                  : `取消收藏不可见作品：${item.postId}`
              "
              @click="removeCollection(item.postId)"
            >
              取消收藏
            </Button>
          </li>
        </ul>

        <div v-if="items.length > 0" class="flex justify-center py-3 text-xs text-muted-foreground">
          <span v-if="collectionsQuery.isFetchingNextPage.value">加载中…</span>
          <div
            v-else-if="collectionsQuery.isFetchNextPageError.value"
            class="flex flex-col items-center gap-2"
            role="alert"
          >
            <p>加载更多失败</p>
            <Button type="button" variant="outline" size="sm" @click="loadMore">
              重试加载更多
            </Button>
          </div>
          <Button v-else-if="hasMore" type="button" variant="outline" size="sm" @click="loadMore">
            加载更多
          </Button>
          <span v-else>没有更多了</span>
        </div>
      </template>
    </section>
  </AppShell>
</template>
