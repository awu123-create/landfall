<script setup lang="ts">
import type { HTMLAttributes } from "vue";
import { cn } from "../../lib/utils";

defineOptions({ inheritAttrs: false });

const props = defineProps<{ class?: HTMLAttributes["class"]; sticky?: boolean }>();
</script>

<template>
  <th
    scope="col"
    v-bind="$attrs"
    :class="
      cn(
        'h-9 px-3 text-left align-middle text-xs font-medium whitespace-nowrap text-muted-foreground',
        props.sticky &&
          'sticky right-0 z-20 border-l border-border/60 bg-[color-mix(in_oklab,var(--muted)_40%,var(--card))]',
        props.class,
      )
    "
  >
    <slot />
  </th>
</template>
