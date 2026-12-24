<script setup lang="ts">
import type { HTMLAttributes } from "vue";
import { cn } from "../../lib/utils";

const modelValue = defineModel<string | number>({ default: "" });

const props = defineProps<{
  class?: HTMLAttributes["class"];
}>();
</script>

<template>
  <input
    v-model="modelValue"
    :class="
      cn(
        'flex h-8 w-full min-w-0 rounded-md border border-input bg-transparent px-2.5 py-1 text-sm transition-colors outline-none placeholder:text-muted-foreground focus-visible:border-ring focus-visible:ring-2 focus-visible:ring-ring/50 disabled:cursor-not-allowed disabled:opacity-50 aria-invalid:border-destructive aria-invalid:ring-2 aria-invalid:ring-destructive/20',
        props.class,
      )
    "
  />
</template>
