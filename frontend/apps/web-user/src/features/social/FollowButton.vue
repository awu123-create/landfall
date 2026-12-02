<script setup lang="ts">
import { Button } from "@landfall/ui";
import { useFollowAction } from "./use-follow-action";

const props = defineProps<{
  userId: string;
  isFollowing: boolean;
  isMutualFollow: boolean;
  isSelf: boolean;
}>();

const emit = defineEmits<{ change: [following: boolean] }>();

const action = useFollowAction(
  {
    userId: () => props.userId,
    isFollowing: () => props.isFollowing,
    isMutualFollow: () => props.isMutualFollow,
    isSelf: () => props.isSelf,
  },
  (following) => emit("change", following),
);
</script>

<template>
  <div class="flex flex-col items-end gap-1">
    <Button v-if="isSelf" type="button" variant="ghost" size="sm" disabled> 本人主页 </Button>
    <Button
      v-else
      type="button"
      size="sm"
      :variant="isFollowing ? 'secondary' : 'default'"
      :disabled="action.isPending.value"
      :aria-busy="action.isPending.value"
      :title="action.hint.value"
      @click="action.handleClick"
    >
      {{ action.isPending.value ? "处理中…" : action.label.value }}
    </Button>
    <p v-if="action.errorMessage.value" role="alert" class="text-xs text-destructive">
      {{ action.errorMessage.value }}
    </p>
  </div>
</template>
