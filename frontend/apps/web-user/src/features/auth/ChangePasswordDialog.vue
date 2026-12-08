<script setup lang="ts">
import { Dialog, DialogContent } from "@landfall/ui";
import ChangePasswordForm from "./ChangePasswordForm.vue";

const props = defineProps<{
  open: boolean;
}>();

const emit = defineEmits<{
  "update:open": [open: boolean];
}>();
</script>

<template>
  <Dialog :open="props.open" @update:open="emit('update:open', $event)">
    <DialogContent class="w-[calc(100%-2rem)] max-w-md">
      <ChangePasswordForm @cancel="emit('update:open', false)" />
    </DialogContent>
  </Dialog>
</template>
