import { BarChart, LineChart, PieChart } from "echarts/charts";
import { GridComponent, LegendComponent, TooltipComponent } from "echarts/components";
import * as echarts from "echarts/core";
import { CanvasRenderer } from "echarts/renderers";
import type { DashboardChartOption } from "./chart-options";

echarts.use([
  BarChart,
  LineChart,
  PieChart,
  GridComponent,
  TooltipComponent,
  LegendComponent,
  CanvasRenderer,
]);

export interface DashboardChartInstance {
  setOption: (option: DashboardChartOption, notMerge?: boolean) => void;
  resize: () => void;
  dispose: () => void;
}

export function createDashboardChart(container: HTMLElement): DashboardChartInstance {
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
