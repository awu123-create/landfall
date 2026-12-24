<script setup lang="ts">
import type { HTMLAttributes } from "vue";
import { cn } from "../../lib/utils";

defineOptions({ inheritAttrs: false });

const props = defineProps<{ class?: HTMLAttributes["class"]; sticky?: boolean }>();
</script>

<template>
  <td
    v-bind="$attrs"
    :class="
      cn(
        'px-3 py-2.5 align-middle',
        props.sticky &&
          'sticky right-0 z-10 border-l border-border/60 bg-card group-hover/row:bg-[color-mix(in_oklab,var(--muted)_50%,var(--card))]',
        props.class,
      )
    "
  >
    <slot />
  </td>
</template>
