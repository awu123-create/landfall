<script setup lang="ts">
import { isApiError } from "@landfall/shared";
import { Button } from "@landfall/ui";
import { computed, ref } from "vue";
import { RouterLink, useRouter } from "vue-router";
import { useMyCollectionsQuery } from "@/features/interaction";
import { AppShell } from "@/layouts";

const router = useRouter();
const page = ref(1);
const collectionsQuery = useMyCollectionsQuery(page);
const items = computed(() => collectionsQuery.data.value?.items ?? []);
const total = computed(() => collectionsQuery.data.value?.total ?? 0);
const hasMore = computed(() => collectionsQuery.data.value?.hasMore ?? false);
const errorMessage = computed(() => {
  const error = collectionsQuery.error.value;
  return error && isApiError(error) ? error.message : null;
});

function openPost(postId: string | undefined): void {
  if (!postId) {
    return;
  }
  void router.push({ name: "post-detail", params: { postId } });
}

function nextPage(): void {
  page.value += 1;
}

function previousPage(): void {
  if (page.value > 1) {
    page.value -= 1;
  }
}
</script>

<template>
  <AppShell>
    <section class="mx-auto flex max-w-3xl flex-col gap-4 px-3 py-4 lg:px-6 lg:py-6">
      <header class="flex items-center justify-between">
        <div>
          <h1 class="text-lg font-semibold text-foreground">我的收藏</h1>
          <p class="text-xs text-muted-foreground">共收藏 {{ total }} 篇作品</p>
        </div>
        <Button as-child variant="ghost" size="sm">
          <RouterLink to="/me">返回我的</RouterLink>
        </Button>
      </header>

      <p v-if="errorMessage" role="alert" class="text-sm text-destructive">{{ errorMessage }}</p>

      <p
        v-if="!collectionsQuery.isPending.value && items.length === 0"
        class="rounded-lg border border-dashed border-border p-6 text-center text-sm text-muted-foreground"
        data-testid="collections-empty"
      >
        还没有收藏作品，去发现页看看，点收藏按钮即可加入这里
      </p>

      <ul class="flex flex-col gap-3">
        <li
          v-for="item in items"
          :key="item.postId"
          class="rounded-lg border border-border p-3"
          data-testid="collection-item"
        >
          <button type="button" class="w-full text-left" @click="openPost(item.postId)">
            <p class="text-sm font-medium text-foreground">
              {{ item.title || (item.content ? item.content.slice(0, 24) : "无标题作品") }}
            </p>
            <p class="mt-1 line-clamp-2 text-xs text-muted-foreground">{{ item.content }}</p>
            <p class="mt-2 text-xs text-muted-foreground">
              {{ item.postType }} · 赞 {{ item.likeCount }} · 藏 {{ item.collectCount }} · 评
              {{ item.commentCount }}
            </p>
          </button>
        </li>
      </ul>

      <div v-if="items.length > 0" class="flex items-center justify-center gap-3">
        <Button variant="outline" size="sm" :disabled="page <= 1" @click="previousPage"
          >上一页</Button
        >
        <span class="text-xs text-muted-foreground">第 {{ page }} 页</span>
        <Button variant="outline" size="sm" :disabled="!hasMore" @click="nextPage">下一页</Button>
      </div>
    </section>
  </AppShell>
</template>
