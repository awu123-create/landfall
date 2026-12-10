import { describe, expect, it } from "vitest";
import { DEFAULT_ADMIN_LANDING, decideAdminRouteGate, resolveSafeAdminRedirect } from "../guard";

const ADMIN = ["admin:access", "admin:stat:view", "admin:user:manage"];

describe("decideAdminRouteGate", () => {
  it("未登录访问受保护页面时跳转登录页", () => {
    expect(
      decideAdminRouteGate({
        routeName: "admin-users",
        requiresAdminAccess: true,
        requiredPermission: "admin:user:manage",
        isAuthenticated: false,
        permissions: [],
      }),
    ).toEqual({ type: "redirect", name: "admin-login" });
  });

  it("未登录可以直接打开登录页", () => {
    expect(
      decideAdminRouteGate({
        routeName: "admin-login",
        requiresAdminAccess: false,
        requiredPermission: null,
        isAuthenticated: false,
        permissions: [],
      }),
    ).toEqual({ type: "allow" });
  });

  it("已登录但缺少 admin:access 时跳转 403 页", () => {
    expect(
      decideAdminRouteGate({
        routeName: "admin-dashboard",
        requiresAdminAccess: true,
        requiredPermission: "admin:stat:view",
        isAuthenticated: true,
        permissions: ["admin:stat:view"],
      }),
    ).toEqual({ type: "redirect", name: "admin-forbidden" });
  });

  it("有后台准入但缺少页面权限点时跳转 403 页", () => {
    expect(
      decideAdminRouteGate({
        routeName: "admin-roles",
        requiresAdminAccess: true,
        requiredPermission: "admin:role:manage",
        isAuthenticated: true,
        permissions: ADMIN,
      }),
    ).toEqual({ type: "redirect", name: "admin-forbidden" });
  });

  it("权限点满足时可以进入管理页", () => {
    expect(
      decideAdminRouteGate({
        routeName: "admin-users",
        requiresAdminAccess: true,
        requiredPermission: "admin:user:manage",
        isAuthenticated: true,
        permissions: ADMIN,
      }),
    ).toEqual({ type: "allow" });
  });

  it("已登录管理员访问登录页会被送回数据概览", () => {
    expect(
      decideAdminRouteGate({
        routeName: "admin-login",
        requiresAdminAccess: false,
        requiredPermission: null,
        isAuthenticated: true,
        permissions: ADMIN,
      }),
    ).toEqual({ type: "redirect", name: "admin-dashboard" });
  });

  it("无后台准入的账号访问登录页会停在 403 页", () => {
    expect(
      decideAdminRouteGate({
        routeName: "admin-login",
        requiresAdminAccess: false,
        requiredPermission: null,
        isAuthenticated: true,
        permissions: ["admin:stat:view"],
      }),
    ).toEqual({ type: "redirect", name: "admin-forbidden" });
  });

  it("403 页允许停留，避免与无权限页面互相跳转", () => {
    expect(
      decideAdminRouteGate({
        routeName: "admin-forbidden",
        requiresAdminAccess: false,
        requiredPermission: null,
        isAuthenticated: true,
        permissions: ADMIN,
      }),
    ).toEqual({ type: "allow" });
  });
});

describe("resolveSafeAdminRedirect", () => {
  it("保留站内相对路径与查询参数", () => {
    expect(resolveSafeAdminRedirect("/users?page=2")).toBe("/users?page=2");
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
