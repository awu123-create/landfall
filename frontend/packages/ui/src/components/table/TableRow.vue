<script setup lang="ts">
import type { HTMLAttributes } from "vue";
import { cn } from "../../lib/utils";

defineOptions({ inheritAttrs: false });

const props = defineProps<{ class?: HTMLAttributes["class"] }>();
</script>

<template>
  <tr
    v-bind="$attrs"
    :class="cn('group/row border-b transition-colors hover:bg-muted/50', props.class)"
  >
    <slot />
  </tr>
</template>
