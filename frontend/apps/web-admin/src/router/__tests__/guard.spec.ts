import { describe, expect, it } from "vitest";
import { DEFAULT_ADMIN_LANDING, decideAdminRouteGate, resolveSafeAdminRedirect } from "../guard";

describe("decideAdminRouteGate", () => {
  it("未登录访问受保护页面时跳转登录页", () => {
    expect(
      decideAdminRouteGate({
        routeName: "admin-dashboard",
        requiresAdminAccess: true,
        isAuthenticated: false,
        hasAdminAccess: false,
      }),
    ).toEqual({ type: "redirect", name: "admin-login" });
  });

  it("未登录可以直接打开登录页", () => {
    expect(
      decideAdminRouteGate({
        routeName: "admin-login",
        requiresAdminAccess: false,
        isAuthenticated: false,
        hasAdminAccess: false,
      }),
    ).toEqual({ type: "allow" });
  });

  it("已登录但缺少 admin:access 时跳转 403 页", () => {
    expect(
      decideAdminRouteGate({
        routeName: "admin-dashboard",
        requiresAdminAccess: true,
        isAuthenticated: true,
        hasAdminAccess: false,
      }),
    ).toEqual({ type: "redirect", name: "admin-forbidden" });
  });

  it("持有 admin:access 的账号可以进入数据概览", () => {
    expect(
      decideAdminRouteGate({
        routeName: "admin-dashboard",
        requiresAdminAccess: true,
        isAuthenticated: true,
        hasAdminAccess: true,
      }),
    ).toEqual({ type: "allow" });
  });

  it("已登录管理员访问登录页会被送回数据概览", () => {
    expect(
      decideAdminRouteGate({
        routeName: "admin-login",
        requiresAdminAccess: false,
        isAuthenticated: true,
        hasAdminAccess: true,
      }),
    ).toEqual({ type: "redirect", name: "admin-dashboard" });
  });

  it("无后台权限的账号访问登录页会停在 403 页", () => {
    expect(
      decideAdminRouteGate({
        routeName: "admin-login",
        requiresAdminAccess: false,
        isAuthenticated: true,
        hasAdminAccess: false,
      }),
    ).toEqual({ type: "redirect", name: "admin-forbidden" });
  });

  it("无后台权限的账号可以停留在 403 页", () => {
    expect(
      decideAdminRouteGate({
        routeName: "admin-forbidden",
        requiresAdminAccess: false,
        isAuthenticated: true,
        hasAdminAccess: false,
      }),
    ).toEqual({ type: "allow" });
  });

  it("有权限时访问 403 页会被送回数据概览", () => {
    expect(
      decideAdminRouteGate({
        routeName: "admin-forbidden",
        requiresAdminAccess: false,
        isAuthenticated: true,
        hasAdminAccess: true,
      }),
    ).toEqual({ type: "redirect", name: "admin-dashboard" });
  });
});

describe("resolveSafeAdminRedirect", () => {
  it("保留站内相对路径与查询参数", () => {
    expect(resolveSafeAdminRedirect("/dashboard?tab=trend")).toBe("/dashboard?tab=trend");
  });

  it.each([
    ["外部绝对地址", "https://evil.example/dashboard"],
    ["协议相对地址", "//evil.example/dashboard"],
    ["反斜杠路径", "\\\\evil.example"],
    ["相对路径", "dashboard"],
    ["控制字符", "/dashboard\u0000"],
    ["非字符串", 42],
    ["缺省", undefined],
  ])("拒绝非法跳转目标：%s", (_label, raw) => {
    expect(resolveSafeAdminRedirect(raw)).toBe(DEFAULT_ADMIN_LANDING);
  });
});
