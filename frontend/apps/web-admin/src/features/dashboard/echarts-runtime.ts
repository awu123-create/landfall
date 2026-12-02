import { BarChart, LineChart } from "echarts/charts";
import { GridComponent, LegendComponent, TooltipComponent } from "echarts/components";
import * as echarts from "echarts/core";
import { CanvasRenderer } from "echarts/renderers";
import type { ActivityTrendChartOption } from "./chart-options";

echarts.use([
  BarChart,
  LineChart,
  GridComponent,
  TooltipComponent,
  LegendComponent,
  CanvasRenderer,
]);

export interface TrendChartInstance {
  setOption: (option: ActivityTrendChartOption, notMerge?: boolean) => void;
  resize: () => void;
  dispose: () => void;
}

export function createTrendChart(container: HTMLElement): TrendChartInstance {
  const chart = echarts.init(container);
  return {
    setOption(option, notMerge = true) {
      chart.setOption(option, notMerge);
    },
    resize() {
      chart.resize();
    },
    dispose() {
      chart.dispose();
    },
  };
}
