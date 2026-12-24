<script setup lang="ts">
import type { HTMLAttributes } from "vue";
import { cn } from "../../lib/utils";

defineOptions({ inheritAttrs: false });

const props = defineProps<{ class?: HTMLAttributes["class"] }>();
</script>

<template>
  <thead v-bind="$attrs" :class="cn('border-b bg-muted/40 text-muted-foreground', props.class)">
    <slot />
  </thead>
</template>
