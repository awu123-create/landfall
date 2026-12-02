<script setup lang="ts">
import { computed } from "vue";
import { RouterLink, useRoute, useRouter } from "vue-router";
import { AuthAccountMenu } from "@/features/auth";
import { type FollowListMode, ProfilePanel } from "@/features/social";

const route = useRoute();
const router = useRouter();

const userId = computed(() => String(route.params.userId ?? ""));

function openFollowList(mode: FollowListMode): void {
  void router.push({
    name: mode === "followers" ? "profile-followers" : "profile-following",
    params: { userId: userId.value },
  });
}
</script>

<template>
  <div class="min-h-screen bg-muted/30">
    <header class="border-b border-border bg-background">
      <div class="mx-auto flex max-w-3xl items-center justify-between gap-4 px-4 py-3">
        <RouterLink to="/" class="text-sm text-muted-foreground hover:text-foreground">
          ← 返回首页
        </RouterLink>
        <AuthAccountMenu />
      </div>
    </header>

    <main class="mx-auto max-w-3xl px-4 py-6">
      <ProfilePanel
        v-if="userId"
        :user-id="userId"
        @open-followers="openFollowList('followers')"
        @open-following="openFollowList('following')"
      />
      <p v-else role="alert" class="text-sm text-destructive">缺少用户标识</p>
    </main>
  </div>
</template>
