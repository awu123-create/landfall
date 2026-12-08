<script setup lang="ts">
import { onBeforeUnmount, ref, watch } from "vue";
import type { DashboardChartOption } from "./chart-options";
import { createDashboardChart, type DashboardChartInstance } from "./echarts-runtime";

const props = withDefaults(
  defineProps<{
    option: DashboardChartOption;
    label: string;
    heightClass?: string;
  }>(),
  {
    heightClass: "h-80",
  },
);

const container = ref<HTMLDivElement | null>(null);
let chartInstance: DashboardChartInstance | null = null;
let resizeObserver: ResizeObserver | null = null;

function disposeChart(): void {
  resizeObserver?.disconnect();
  resizeObserver = null;
  chartInstance?.dispose();
  chartInstance = null;
}

function syncChart(): void {
  const el = container.value;
  if (!el) {
    disposeChart();
    return;
  }
  if (!chartInstance) {
    chartInstance = createDashboardChart(el);
    if (typeof ResizeObserver !== "undefined") {
      resizeObserver = new ResizeObserver(() => {
        chartInstance?.resize();
      });
      resizeObserver.observe(el);
    }
  }
  chartInstance.setOption(props.option, true);
}

watch([container, () => props.option], () => syncChart(), { flush: "post", immediate: true });

onBeforeUnmount(() => {
  disposeChart();
});
</script>

<template>
  <div ref="container" :class="['w-full', heightClass]" role="img" :aria-label="label" />
</template>
