<script setup lang="ts">
import { isApiError } from "@landfall/shared";
import { Button, Skeleton } from "@landfall/ui";
import { computed, ref } from "vue";
import { RouterLink, useRouter } from "vue-router";
import {
  flattenPostPages,
  useAuthorPostsQuery,
  useOpenAuthorProfile,
  WaterfallGrid,
} from "@/features/feed";
import { useProfileQuery } from "./queries";
import ProfileCard from "./ProfileCard.vue";
import ProfileEditDialog from "./ProfileEditDialog.vue";

const props = defineProps<{ userId: string }>();
const emit = defineEmits<{ openFollowers: []; openFollowing: [] }>();

const router = useRouter();
const openAuthorProfile = useOpenAuthorProfile();
const profileQuery = useProfileQuery(() => props.userId);
const worksQuery = useAuthorPostsQuery(() => props.userId);

const profile = computed(() => profileQuery.data.value ?? null);
const isEditOpen = ref(false);
const works = computed(() => flattenPostPages(worksQuery.data.value?.pages ?? []));

function loadMoreWorks(): void {
  if (worksQuery.hasNextPage.value && !worksQuery.isFetchingNextPage.value) {
    void worksQuery.fetchNextPage();
  }
}

const errorMessage = computed(() => {
  const error = profileQuery.error.value;
  if (!isApiError(error)) {
    return "无法连接后端服务，请稍后重试";
  }
  if (error.code === 50002) {
    return "该用户不存在或已停用";
  }
  return error.traceId ? `${error.message}（traceId: ${error.traceId}）` : error.message;
});

function openPost(postId: string): void {
  void router.push({ name: "post-detail", params: { postId } });
}
</script>

<template>
  <div class="space-y-6">
    <Skeleton
      v-if="profileQuery.isPending.value"
      class="h-44 w-full"
      aria-label="正在加载个人主页"
    />

    <div
      v-else-if="profileQuery.isError.value"
      role="alert"
      class="flex flex-col items-center gap-3 rounded-card bg-card py-12 shadow-card"
    >
      <p class="text-sm text-muted-foreground">{{ errorMessage }}</p>
      <Button type="button" variant="outline" @click="profileQuery.refetch()"> 重新加载 </Button>
    </div>

    <template v-else-if="profile">
      <ProfileCard
        :profile="profile"
        @open-followers="emit('openFollowers')"
        @open-following="emit('openFollowing')"
      />

      <section class="space-y-3">
        <div class="flex items-center justify-between gap-3">
          <h2 class="text-base font-semibold text-foreground">作品</h2>
          <div v-if="profile.self" class="flex items-center gap-3">
            <Button type="button" variant="outline" size="sm" @click="isEditOpen = true">
              编辑资料
            </Button>
            <RouterLink
              to="/my-posts"
              class="text-sm text-muted-foreground transition-colors hover:text-foreground"
            >
              管理我的作品
            </RouterLink>
          </div>
        </div>

        <ProfileEditDialog
          v-if="profile.self"
          v-model:open="isEditOpen"
          :nickname="profile.nickname"
          :bio="profile.bio"
        />

        <WaterfallGrid
          :posts="works"
          :is-loading="worksQuery.isPending.value"
          :is-error="worksQuery.isError.value && works.length === 0"
          :has-more="worksQuery.hasNextPage.value"
          :is-fetching-more="worksQuery.isFetchingNextPage.value"
          :is-load-more-error="worksQuery.isFetchNextPageError.value"
          empty-title="还没有作品"
          @select="openPost"
          @author="openAuthorProfile"
          @load-more="loadMoreWorks"
          @retry="worksQuery.refetch()"
        />
      </section>
    </template>
  </div>
</template>
