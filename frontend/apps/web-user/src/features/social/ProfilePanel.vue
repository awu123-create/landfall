<script setup lang="ts">
import { isApiError } from "@landfall/shared";
import { Skeleton } from "@landfall/ui";
import { computed } from "vue";
import { useProfileQuery } from "./queries";
import ProfileCard from "./ProfileCard.vue";

const props = defineProps<{ userId: string }>();
const emit = defineEmits<{ openFollowers: []; openFollowing: [] }>();

const profileQuery = useProfileQuery(() => props.userId);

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
</script>

<template>
  <div class="space-y-4">
    <Skeleton
      v-if="profileQuery.isPending.value"
      class="h-44 w-full"
      aria-label="正在加载个人主页"
    />

    <p
      v-else-if="profileQuery.isError.value"
      role="alert"
      class="rounded-lg border border-destructive/40 bg-destructive/5 p-4 text-sm text-destructive"
    >
      {{ errorMessage }}
    </p>

    <ProfileCard
      v-else-if="profileQuery.data.value"
      :profile="profileQuery.data.value"
      @open-followers="emit('openFollowers')"
      @open-following="emit('openFollowing')"
    />
  </div>
</template>
