/**
 * 演示数据开关。
 *
 * <p>前端已接真接口（`queries.ts`），但答辩/离线演示常常没有后端可连。本开关用于在
 * **不连接后端**的情况下展示完整页面：默认开启（\`VITE_USE_MOCK_FEED\` 未设置时视为 true），
 * 设成 \`false\` 即切回真实接口。
 *
 * <p>开启时页面会显示「演示数据」角标，避免把假数据误当真实结果。
 */
export function isMockFeedEnabled(): boolean {
  return import.meta.env.VITE_USE_MOCK_FEED !== "false";
}
