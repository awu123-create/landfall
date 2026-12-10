import { AUTH_ERROR_CODES, ApiError } from "@landfall/shared";
import { describe, expect, it } from "vitest";
import { formatAdminLoginError, validateAdminLoginForm } from "../validation";

function createApiError(options: {
  code: number | null;
  message: string;
  httpStatus: number;
  traceId?: string;
}): ApiError {
  return new ApiError(options);
}

describe("validateAdminLoginForm", () => {
  it("账号与密码为空时逐字段报错", () => {
    const result = validateAdminLoginForm({ account: "  ", password: "" });

    expect(result).toEqual({
      ok: false,
      errors: {
        account: "请输入管理员用户名或邮箱",
        password: "请输入登录密码",
      },
    });
  });

  it("提交前裁剪账号首尾空格", () => {
    const result = validateAdminLoginForm({
      account: "  admin@landfall.dev ",
      password: "Admin@123",
    });

    expect(result).toEqual({
      ok: true,
      data: { account: "admin@landfall.dev", password: "Admin@123" },
    });
  });

  it("账号超过长度上限时报错", () => {
    const result = validateAdminLoginForm({ account: `${"a".repeat(129)}`, password: "Admin@123" });

    expect(result.ok).toBe(false);
    if (!result.ok) {
      expect(result.errors.account).toBe("账号长度不能超过 128 位");
    }
  });

  it("密码超过长度上限时报错", () => {
    const result = validateAdminLoginForm({ account: "admin", password: "p".repeat(65) });

    expect(result.ok).toBe(false);
    if (!result.ok) {
      expect(result.errors.password).toBe("密码长度不能超过 64 位");
    }
  });
});

describe("formatAdminLoginError", () => {
  it("把账号密码错误映射为可读提示", () => {
    expect(
      formatAdminLoginError(
        createApiError({ code: 20103, message: "账号或密码错误", httpStatus: 401 }),
      ),
    ).toBe("账号或密码错误，请检查后重试");
  });

  it("把缺少 admin:access 映射为后台准入提示", () => {
    expect(
      formatAdminLoginError(
        createApiError({
          code: AUTH_ERROR_CODES.ADMIN_ACCESS_DENIED,
          message: "无后台访问权限",
          httpStatus: 403,
        }),
      ),
    ).toBe("该账号没有后台访问权限，请使用管理员账号登录");
  });

  it("把封禁账号映射为封禁提示", () => {
    expect(
      formatAdminLoginError(
        createApiError({
          code: AUTH_ERROR_CODES.ACCOUNT_BANNED,
          message: "账号已被封禁",
          httpStatus: 403,
        }),
      ),
    ).toBe("该账号已被封禁，无法登录管理后台");
  });

  it("服务端 5xx 保留 traceId 便于排查", () => {
    expect(
      formatAdminLoginError(
        createApiError({
          code: 10500,
          message: "服务器内部错误",
          httpStatus: 500,
          traceId: "trace-9f2c",
        }),
      ),
    ).toBe("服务器内部错误（traceId: trace-9f2c）");
  });

  it("非 ApiError 给出通用失败提示", () => {
    expect(formatAdminLoginError(new Error("boom"))).toBe("登录失败，请稍后重试");
  });
});
