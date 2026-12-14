import { describe, expect, it } from "vitest";
import {
  decideAdminRouteGate,
  resolveFirstPermittedAdminRoute,
  resolvePostLoginRedirect,
} from "../guard";

const ADMIN = ["admin:access", "admin:stat:view", "admin:user:manage"];
const COMMENT_MODERATOR = ["admin:access", "admin:comment:manage"];
const AUDIT_REVIEWER = ["admin:access", "admin:audit:review"];
const WORD_MANAGER = ["admin:access", "admin:word:manage"];

function loginGate(permissions: readonly string[]) {
  return decideAdminRouteGate({
    routeName: "admin-login",
    requiresAdminAccess: false,
    requiredPermission: null,
    isAuthenticated: true,
    permissions,
  });
}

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

  it("有后台准入但缺少页面权限点时，显式书签仍跳转 403 页", () => {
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
    expect(loginGate(ADMIN)).toEqual({ type: "redirect", name: "admin-dashboard" });
  });

  it("无统计权限的评论审核员访问登录页会落到评论管理", () => {
    expect(loginGate(COMMENT_MODERATOR)).toEqual({
      type: "redirect",
      name: "admin-comments",
    });
  });

  it("无统计权限的敏感词管理员访问登录页会落到敏感词库", () => {
    expect(loginGate(WORD_MANAGER)).toEqual({ type: "redirect", name: "admin-words" });
  });

  it("仅持内容复审权限的审核员访问登录页会落到内容复审队列", () => {
    expect(loginGate(AUDIT_REVIEWER)).toEqual({ type: "redirect", name: "admin-audit-queue" });
  });

  it("只有后台准入而没有任何模块权限时访问登录页会落到 403", () => {
    expect(loginGate(["admin:access"])).toEqual({
      type: "redirect",
      name: "admin-forbidden",
    });
  });

  it("无后台准入的账号访问登录页会停在 403 页", () => {
    expect(loginGate(["admin:stat:view"])).toEqual({
      type: "redirect",
      name: "admin-forbidden",
    });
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

describe("resolveFirstPermittedAdminRoute", () => {
  it("按主导航顺序选择根路径和登录后的首个可访问页面", () => {
    expect(
      resolveFirstPermittedAdminRoute(["admin:access", "admin:word:manage", "admin:comment:manage"])
        ?.name,
    ).toBe("admin-comments");
  });

  it("只有后台准入时没有可访问功能页", () => {
    expect(resolveFirstPermittedAdminRoute(["admin:access"])).toBeNull();
  });
});

describe("resolvePostLoginRedirect", () => {
  it("保留当前账号有权访问的站内功能页与查询参数", () => {
    expect(resolvePostLoginRedirect("/users?page=2", ADMIN)).toBe("/users?page=2");
    expect(resolvePostLoginRedirect("/comments?status=SHADOW_HIDDEN", COMMENT_MODERATOR)).toBe(
      "/comments?status=SHADOW_HIDDEN",
    );
  });

  it.each(["/dashboard", "/roles", "/403", "/login", "/"])(
    "评论审核员的旧回跳目标 %s 无权限或不可用时回退评论管理",
    (raw) => {
      expect(resolvePostLoginRedirect(raw, COMMENT_MODERATOR)).toBe("/comments");
    },
  );

  it("敏感词管理员的旧数据概览回跳目标回退敏感词库", () => {
    expect(resolvePostLoginRedirect("/dashboard", WORD_MANAGER)).toBe("/words");
  });

  it("仅持后台准入时，未知目标与无权限目标都回退 403", () => {
    expect(resolvePostLoginRedirect("/dashboard", ["admin:access"])).toBe("/403");
    expect(resolvePostLoginRedirect("/unknown", ["admin:access"])).toBe("/403");
  });

  it.each([
    ["外部绝对地址", "https://evil.example/dashboard"],
    ["协议相对地址", "//evil.example/dashboard"],
    ["反斜杠路径", "\\\\evil.example"],
    ["相对路径", "dashboard"],
    ["控制字符", "/dashboard\u0000"],
    ["删除控制字符", "/dashboard\u007f"],
    ["非字符串", 42],
    ["缺省", undefined],
  ])("拒绝非法跳转目标：%s", (_label, raw) => {
    expect(resolvePostLoginRedirect(raw, ADMIN)).toBe("/dashboard");
  });
});
