<script setup lang="ts">
import { computed } from "vue";
import { RouterLink, useRoute, useRouter } from "vue-router";
import { AuthAccountMenu } from "@/features/auth";
import { type FollowListMode, FollowListPanel } from "@/features/social";

const route = useRoute();
const router = useRouter();

const userId = computed(() => String(route.params.userId ?? ""));
const mode = computed<FollowListMode>(() =>
  route.name === "profile-following" ? "following" : "followers",
);
const page = computed(() => {
  const parsed = Number(route.query.page ?? 1);
  return Number.isInteger(parsed) && parsed >= 1 ? parsed : 1;
});

function selectMode(nextMode: FollowListMode): void {
  void router.push({
    name: nextMode === "followers" ? "profile-followers" : "profile-following",
    params: { userId: userId.value },
  });
}

function changePage(nextPage: number): void {
  void router.push({
    name: mode.value === "followers" ? "profile-followers" : "profile-following",
    params: { userId: userId.value },
    query: { page: String(nextPage) },
  });
}
</script>

<template>
  <div class="min-h-screen bg-muted/30">
    <header class="border-b border-border bg-background">
      <div class="mx-auto flex max-w-3xl items-center justify-between gap-4 px-4 py-3">
        <RouterLink
          :to="{ name: 'profile', params: { userId } }"
          class="text-sm text-muted-foreground hover:text-foreground"
        >
          ← 返回主页
        </RouterLink>
        <AuthAccountMenu />
      </div>
    </header>

    <main class="mx-auto max-w-3xl px-4 py-6">
      <FollowListPanel
        v-if="userId"
        :user-id="userId"
        :mode="mode"
        :page="page"
        @select-mode="selectMode"
        @change-page="changePage"
      />
      <p v-else role="alert" class="text-sm text-destructive">缺少用户标识</p>
    </main>
  </div>
</template>
