<script setup lang="ts">
import type { HTMLAttributes } from "vue";
import { cn } from "../../lib/utils";

defineOptions({ inheritAttrs: false });

const props = withDefaults(
  defineProps<{
    modelValue?: boolean;
    class?: HTMLAttributes["class"];
  }>(),
  { modelValue: undefined },
);

const emit = defineEmits<{
  "update:modelValue": [value: boolean];
}>();

function handleChange(event: Event): void {
  emit("update:modelValue", (event.target as HTMLInputElement).checked);
}
</script>

<template>
  <input
    type="checkbox"
    @change="handleChange"
    v-bind="$attrs"
    :checked="
      props.modelValue !== undefined ? props.modelValue : ($attrs.checked as boolean | undefined)
    "
    :class="
      cn(
        'size-4 shrink-0 cursor-pointer rounded border-input accent-primary outline-none focus-visible:ring-2 focus-visible:ring-ring/50 disabled:cursor-not-allowed disabled:opacity-50',
        props.class,
      )
    "
  />
</template>
