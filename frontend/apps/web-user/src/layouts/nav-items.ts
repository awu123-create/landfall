import { Bookmark, Compass, Plus, User, Users } from "@lucide/vue";
import type { Component } from "vue";

/** 用户端主导航项。`to` 为空表示该入口尚未落盘，渲染为禁用态而不是死链。 */
export interface AppNavItem {
  /** 稳定标识，用于判断选中态与测试定位 */
  key: string;
  label: string;
  icon: Component;
  to?: string;
}

export const APP_NAV_ITEMS: readonly AppNavItem[] = [
  { key: "discover", label: "发现", icon: Compass, to: "/" },
  { key: "following", label: "关注", icon: Users, to: "/following" },
  { key: "publish", label: "发布", icon: Plus, to: "/publish" },
  { key: "collections", label: "收藏", icon: Bookmark, to: "/collections" },
  // 「我的」按设计落在个人主页上（主页头 + 作品网格），/me 负责按登录态跳转。
  { key: "my-posts", label: "我的", icon: User, to: "/me" },
];
