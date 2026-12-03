<script setup lang="ts">
import { Skeleton } from "@landfall/ui";
import { watch } from "vue";
import { useRouter } from "vue-router";
import { useCurrentUserQuery } from "@/features/auth";
import { useAuthSessionStore } from "@/stores/auth-session";

/**
 * 「我的作品」入口的中转页。
 *
 * <p>按设计，个人作品展示在**个人主页**上（主页头 + 作品网格），因此本页不做独立列表，
 * 只负责把访问者带到自己的 `/u/:userId`；未登录时拉起登录框并回首页。
 * 作品管理（私密、仅好友、已下架）仍在 `/my-posts`，由个人主页后续挂入口。
 */
const router = useRouter();
const authSession = useAuthSessionStore();
const currentUserQuery = useCurrentUserQuery();

watch(
  () => [currentUserQuery.data.value, currentUserQuery.isError.value] as const,
  ([user]) => {
    if (user) {
      void router.replace({ name: "profile", params: { userId: user.userId } });
      return;
    }
    if (!authSession.token) {
      authSession.openAuthDialog("login", "登录后即可查看你的主页与作品");
      void router.replace({ name: "discover" });
      return;
    }
    if (currentUserQuery.isError.value) {
      authSession.openAuthDialog("login", "登录状态已失效，请重新登录");
      void router.replace({ name: "discover" });
    }
  },
  { immediate: true },
);
</script>

<template>
  <div class="mx-auto max-w-3xl space-y-3 px-4 py-8">
    <Skeleton class="h-24 w-full rounded-card" aria-label="正在跳转到你的主页" />
    <Skeleton class="h-64 w-full rounded-card" />
  </div>
</template>
