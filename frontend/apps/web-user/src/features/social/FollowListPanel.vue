<script setup lang="ts">
import { isApiError } from "@landfall/shared";
import { Avatar, AvatarFallback, AvatarImage, Button, Skeleton } from "@landfall/ui";
import { computed } from "vue";
import { useCurrentUserQuery } from "@/features/auth";
import FollowButton from "./FollowButton.vue";
import { type FollowListMode, useFollowListQuery } from "./queries";

const props = defineProps<{ userId: string; mode: FollowListMode; page: number }>();
const emit = defineEmits<{ selectMode: [mode: FollowListMode]; changePage: [page: number] }>();

const listQuery = useFollowListQuery(
  () => props.userId,
  () => props.mode,
  () => props.page,
);

const currentUserQuery = useCurrentUserQuery();
const viewerId = computed(() => currentUserQuery.data.value?.userId ?? null);

const items = computed(() => listQuery.data.value?.items ?? []);
const total = computed(() => listQuery.data.value?.total ?? 0);
const pageSize = computed(() => listQuery.data.value?.pageSize ?? 20);
const totalPages = computed(() => Math.max(1, Math.ceil(total.value / pageSize.value)));

const title = computed(() => (props.mode === "followers" ? "粉丝" : "关注"));
const emptyText = computed(() =>
  props.mode === "followers" ? "还没有粉丝。" : "还没有关注任何人。",
);

const errorMessage = computed(() => {
  const error = listQuery.error.value;
  if (!isApiError(error)) {
    return "无法连接后端服务，请稍后重试";
  }
  if (error.code === 50002) {
    return "该用户不存在或已停用";
  }
  return error.traceId ? `${error.message}（traceId: ${error.traceId}）` : error.message;
});

function goToPage(nextPage: number): void {
  if (nextPage < 1 || nextPage > totalPages.value) {
    return;
  }
  emit("changePage", nextPage);
}
</script>

<template>
  <div class="space-y-4">
    <div class="flex items-center justify-between gap-3">
      <div class="flex items-baseline gap-2">
        <h2 class="text-lg font-semibold text-foreground">{{ title }}列表</h2>
        <span class="text-sm text-muted-foreground">共 {{ total }} 人</span>
      </div>
      <div class="flex gap-2">
        <Button
          type="button"
          size="sm"
          :variant="mode === 'followers' ? 'default' : 'outline'"
          aria-label="查看粉丝列表"
          :aria-pressed="mode === 'followers'"
          @click="emit('selectMode', 'followers')"
        >
          粉丝
        </Button>
        <Button
          type="button"
          size="sm"
          :variant="mode === 'following' ? 'default' : 'outline'"
          aria-label="查看关注列表"
          :aria-pressed="mode === 'following'"
          @click="emit('selectMode', 'following')"
        >
          关注
        </Button>
      </div>
    </div>

    <p
      v-if="listQuery.isError.value"
      role="alert"
      class="rounded-lg border border-destructive/40 bg-destructive/5 p-4 text-sm text-destructive"
    >
      {{ errorMessage }}
    </p>

    <ul v-else-if="listQuery.isPending.value" class="space-y-2" aria-label="正在加载列表">
      <li v-for="index in 3" :key="index">
        <Skeleton class="h-16 w-full" />
      </li>
    </ul>

    <p
      v-else-if="items.length === 0"
      class="rounded-lg border border-dashed border-border p-6 text-center text-sm text-muted-foreground"
    >
      {{ emptyText }}
    </p>

    <ul v-else class="divide-y divide-border rounded-lg border border-border bg-card">
      <li v-for="item in items" :key="item.userId" class="flex items-center gap-3 p-4">
        <Avatar class="size-12 shrink-0">
          <AvatarImage
            v-if="item.avatarUrl"
            :src="item.avatarUrl"
            :alt="`${item.nickname}的头像`"
          />
          <AvatarFallback>{{ item.nickname.slice(0, 1).toUpperCase() }}</AvatarFallback>
        </Avatar>
        <div class="min-w-0 flex-1">
          <p class="truncate text-sm font-medium text-foreground">{{ item.nickname }}</p>
          <p class="truncate text-xs text-muted-foreground">
            {{ item.bio || "这个人很神秘，还没有填写简介。" }}
          </p>
        </div>
        <FollowButton
          :user-id="item.userId"
          :is-following="item.following"
          :is-mutual-follow="item.mutualFollow"
          :is-self="item.userId === viewerId"
        />
      </li>
    </ul>

    <div v-if="totalPages > 1" class="flex items-center justify-center gap-3">
      <Button
        type="button"
        variant="outline"
        size="sm"
        :disabled="page <= 1"
        aria-label="上一页"
        @click="goToPage(page - 1)"
      >
        上一页
      </Button>
      <span class="text-sm text-muted-foreground">第 {{ page }} / {{ totalPages }} 页</span>
      <Button
        type="button"
        variant="outline"
        size="sm"
        :disabled="page >= totalPages"
        aria-label="下一页"
        @click="goToPage(page + 1)"
      >
        下一页
      </Button>
    </div>
  </div>
</template>
