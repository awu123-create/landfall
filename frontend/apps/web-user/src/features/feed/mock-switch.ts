/**
 * 离线演示数据开关。
 *
 * 默认关闭（直接请求真实后端接口）；仅当显式设置 `VITE_USE_MOCK_FEED=true` 时启用本地演示数据并展示「演示数据」角标。
 */
export function isMockFeedEnabled(): boolean {
  return import.meta.env.VITE_USE_MOCK_FEED === "true";
}
