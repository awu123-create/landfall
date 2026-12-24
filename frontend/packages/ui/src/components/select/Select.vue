<script setup lang="ts">
import type { HTMLAttributes } from "vue";
import { cn } from "../../lib/utils";

defineOptions({ inheritAttrs: false });

const props = defineProps<{
  modelValue?: string | number;
  class?: HTMLAttributes["class"];
}>();

const emit = defineEmits<{
  "update:modelValue": [value: string];
}>();

function handleChange(event: Event): void {
  emit("update:modelValue", (event.target as HTMLSelectElement).value);
}
</script>

<template>
  <select
    @change="handleChange"
    v-bind="$attrs"
    :value="
      props.modelValue !== undefined
        ? props.modelValue
        : ($attrs.value as string | number | undefined)
    "
    :class="
      cn(
        'flex h-8 w-full min-w-0 rounded-md border border-input bg-background px-2.5 py-1 text-sm text-foreground outline-none transition-colors focus-visible:border-ring focus-visible:ring-2 focus-visible:ring-ring/50 disabled:cursor-not-allowed disabled:opacity-50 aria-invalid:border-destructive aria-invalid:ring-2 aria-invalid:ring-destructive/20',
        props.class,
      )
    "
  >
    <slot />
  </select>
</template>
