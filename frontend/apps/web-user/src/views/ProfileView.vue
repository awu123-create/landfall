<script setup lang="ts">
import { computed } from "vue";
import { useRoute, useRouter } from "vue-router";
import { type FollowListMode, ProfilePanel } from "@/features/social";
import { AppShell } from "@/layouts";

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
  <AppShell>
    <div class="mx-auto max-w-3xl px-3 py-4 lg:px-6 lg:py-6">
      <ProfilePanel
        v-if="userId"
        :user-id="userId"
        @open-followers="openFollowList('followers')"
        @open-following="openFollowList('following')"
      />
      <p v-else role="alert" class="text-sm text-destructive">缺少用户标识</p>
    </div>
  </AppShell>
</template>
