<script setup lang="ts">
import { Button } from "@landfall/ui";
import { Copy } from "@lucide/vue";
import { computed, onBeforeUnmount, ref } from "vue";

const props = withDefaults(
  defineProps<{
    value: string;
    label?: string;
  }>(),
  { label: "ID" },
);

const feedback = ref<"已复制" | "复制失败" | null>(null);
let resetTimer: ReturnType<typeof setTimeout> | undefined;
let unmounted = false;

const shortValue = computed(() =>
  props.value.length > 14 ? `${props.value.slice(0, 8)}…${props.value.slice(-4)}` : props.value,
);

function clearResetTimer(): void {
  if (resetTimer !== undefined) {
    clearTimeout(resetTimer);
    resetTimer = undefined;
  }
}

async function copyValue(): Promise<void> {
  clearResetTimer();
  try {
    if (!navigator.clipboard?.writeText) {
      throw new Error("Clipboard API unavailable");
    }
    await navigator.clipboard.writeText(props.value);
    if (unmounted) return;
    feedback.value = "已复制";
  } catch {
    if (unmounted) return;
    feedback.value = "复制失败";
  }
  resetTimer = setTimeout(() => {
    feedback.value = null;
    resetTimer = undefined;
  }, 1500);
}

onBeforeUnmount(() => {
  unmounted = true;
  clearResetTimer();
});
</script>

<template>
  <span class="inline-flex items-center gap-0.5 whitespace-nowrap">
    <code :title="props.value" class="font-mono text-xs whitespace-nowrap text-muted-foreground">
      {{ shortValue }}
    </code>
    <Button
      type="button"
      variant="ghost"
      size="icon-sm"
      class="size-5"
      :aria-label="`复制${label} ${props.value}`"
      @click.stop="copyValue"
    >
      <Copy class="size-3" aria-hidden="true" />
    </Button>
    <span
      aria-live="polite"
      class="text-xs"
      :class="feedback === '复制失败' ? 'text-destructive' : 'text-muted-foreground'"
    >
      {{ feedback }}
    </span>
  </span>
</template>
