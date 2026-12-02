import { AUTH_ERROR_CODES, ApiError } from "@landfall/shared";
import { describe, expect, it } from "vitest";
import {
  USER_AUTH_ERROR_CODES,
  formatAuthError,
  validateLoginForm,
  validateRegisterForm,
} from "../validation";

describe("auth form validation", () => {
  it("normalizes valid login payload by trimming account while preserving password", () => {
    const result = validateLoginForm({
      account: "  asuka_01  ",
      password: "  Secret123 ",
    });

    expect(result).toEqual({
      ok: true,
      data: {
        account: "asuka_01",
        password: "  Secret123 ",
      },
    });
  });

  it("rejects blank, whitespace-only, or overlong login inputs", () => {
    const blankResult = validateLoginForm({ account: "   ", password: "        " });
    expect(blankResult.ok).toBe(false);
    if (!blankResult.ok) {
      expect(blankResult.errors.account).toBeTruthy();
      expect(blankResult.errors.password).toBeTruthy();
    }

    const overlongResult = validateLoginForm({
      account: "a".repeat(129),
      password: "p".repeat(65),
    });
    expect(overlongResult.ok).toBe(false);
    if (!overlongResult.ok) {
      expect(overlongResult.errors.account).toContain("128");
      expect(overlongResult.errors.password).toContain("64");
    }
  });

  it("validates register payload and omits blank nickname", () => {
    const result = validateRegisterForm({
      username: "  landfall_user ",
      email: "  user@landfall.local  ",
      password: "Password123",
      confirmPassword: "Password123",
      nickname: "   ",
    });

    expect(result).toEqual({
      ok: true,
      data: {
        username: "landfall_user",
        email: "user@landfall.local",
        password: "Password123",
        nickname: undefined,
      },
    });
  });

  it("rejects invalid register username, email, whitespace/short password, and mismatched confirmation", () => {
    const result = validateRegisterForm({
      username: "ab-",
      email: "invalid-email",
      password: "        ",
      confirmPassword: "other",
      nickname: "n".repeat(65),
    });

    expect(result.ok).toBe(false);
    if (!result.ok) {
      expect(result.errors.username).toBeTruthy();
      expect(result.errors.email).toBeTruthy();
      expect(result.errors.password).toBeTruthy();
      expect(result.errors.confirmPassword).toBeTruthy();
      expect(result.errors.nickname).toBeTruthy();
    }
  });
});

describe("formatAuthError", () => {
  it("maps known numeric auth error codes without relying on server message text", () => {
    expect(
      formatAuthError(
        new ApiError({
          code: USER_AUTH_ERROR_CODES.USERNAME_ALREADY_EXISTS,
          message: "raw",
          httpStatus: 400,
        }),
      ),
    ).toContain("用户名");
    expect(
      formatAuthError(
        new ApiError({
          code: USER_AUTH_ERROR_CODES.EMAIL_ALREADY_EXISTS,
          message: "raw",
          httpStatus: 400,
        }),
      ),
    ).toContain("邮箱");
    expect(
      formatAuthError(
        new ApiError({
          code: USER_AUTH_ERROR_CODES.INVALID_CREDENTIALS,
          message: "raw",
          httpStatus: 400,
        }),
      ),
    ).toContain("账号或密码");
    expect(
      formatAuthError(
        new ApiError({ code: AUTH_ERROR_CODES.ACCOUNT_BANNED, message: "raw", httpStatus: 403 }),
      ),
    ).toContain("封禁");
    expect(
      formatAuthError(
        new ApiError({ code: AUTH_ERROR_CODES.SESSION_EXPIRED, message: "raw", httpStatus: 401 }),
      ),
    ).toContain("失效");
  });

  it("includes traceId for server 5xx errors and falls back cleanly for unknown errors", () => {
    const serverError = new ApiError({
      code: 10500,
      message: "服务器内部错误",
      httpStatus: 500,
      traceId: "trace-abc-123",
    });
    expect(formatAuthError(serverError)).toContain("trace-abc-123");
    expect(formatAuthError(new Error("boom"))).toBe("请求失败，请检查网络连接后重试");
  });
});
