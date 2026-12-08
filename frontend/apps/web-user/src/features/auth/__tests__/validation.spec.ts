import { AUTH_ERROR_CODES, ApiError } from "@landfall/shared";
import { describe, expect, it } from "vitest";
import {
  USER_AUTH_ERROR_CODES,
  formatAuthError,
  validateChangePasswordForm,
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

describe("change password form validation", () => {
  it.each(["", "   "])("rejects an empty or whitespace-only old password: %j", (oldPassword) => {
    const result = validateChangePasswordForm({
      oldPassword,
      newPassword: "NewPassword123",
      confirmNewPassword: "NewPassword123",
    });

    expect(result.ok).toBe(false);
    if (!result.ok) {
      expect(result.errors.oldPassword).toBe("请输入原密码");
    }
  });

  it("rejects an old password longer than 64 characters without imposing a minimum", () => {
    const overlongResult = validateChangePasswordForm({
      oldPassword: "o".repeat(65),
      newPassword: "NewPassword123",
      confirmNewPassword: "NewPassword123",
    });
    expect(overlongResult.ok).toBe(false);
    if (!overlongResult.ok) {
      expect(overlongResult.errors.oldPassword).toContain("64");
    }

    const shortOldPasswordResult = validateChangePasswordForm({
      oldPassword: "x",
      newPassword: "NewPassword123",
      confirmNewPassword: "NewPassword123",
    });
    expect(shortOldPasswordResult).toEqual({
      ok: true,
      data: { oldPassword: "x", newPassword: "NewPassword123" },
    });
  });

  it.each(["", "        "])(
    "rejects an empty or whitespace-only new password: %j",
    (newPassword) => {
      const result = validateChangePasswordForm({
        oldPassword: "OldPassword123",
        newPassword,
        confirmNewPassword: newPassword,
      });

      expect(result.ok).toBe(false);
      if (!result.ok) {
        expect(result.errors.newPassword).toBe("请输入新密码");
      }
    },
  );

  it.each([7, 65])("rejects a new password with invalid raw length %i", (length) => {
    const newPassword = "n".repeat(length);
    const result = validateChangePasswordForm({
      oldPassword: "OldPassword123",
      newPassword,
      confirmNewPassword: newPassword,
    });

    expect(result.ok).toBe(false);
    if (!result.ok) {
      expect(result.errors.newPassword).toContain("8~64");
    }
  });

  it.each([8, 64])("accepts a new password at raw length boundary %i", (length) => {
    const newPassword = "n".repeat(length);
    const result = validateChangePasswordForm({
      oldPassword: "OldPassword123",
      newPassword,
      confirmNewPassword: newPassword,
    });

    expect(result).toEqual({
      ok: true,
      data: { oldPassword: "OldPassword123", newPassword },
    });
  });

  it("preserves password whitespace, compares raw values, and omits confirmation from payload", () => {
    const result = validateChangePasswordForm({
      oldPassword: "  SamePassword123  ",
      newPassword: "SamePassword123",
      confirmNewPassword: "SamePassword123",
    });

    expect(result).toEqual({
      ok: true,
      data: {
        oldPassword: "  SamePassword123  ",
        newPassword: "SamePassword123",
      },
    });
  });

  it("rejects a new password identical to the non-blank old password", () => {
    const result = validateChangePasswordForm({
      oldPassword: "SamePassword123",
      newPassword: "SamePassword123",
      confirmNewPassword: "SamePassword123",
    });

    expect(result.ok).toBe(false);
    if (!result.ok) {
      expect(result.errors.newPassword).toBe("新密码不能与原密码相同");
    }
  });

  it.each([
    { confirmNewPassword: "", message: "请再次输入新密码" },
    { confirmNewPassword: "   ", message: "请再次输入新密码" },
    { confirmNewPassword: "DifferentPassword123", message: "两次输入的新密码不一致" },
  ])("rejects invalid new password confirmation: %j", ({ confirmNewPassword, message }) => {
    const result = validateChangePasswordForm({
      oldPassword: "OldPassword123",
      newPassword: "NewPassword123",
      confirmNewPassword,
    });

    expect(result.ok).toBe(false);
    if (!result.ok) {
      expect(result.errors.confirmNewPassword).toBe(message);
    }
  });
});

describe("formatAuthError", () => {
  it("maps 20104 to a specific old-password error", () => {
    expect(USER_AUTH_ERROR_CODES.INVALID_OLD_PASSWORD).toBe(20104);
    expect(
      formatAuthError(
        new ApiError({
          code: USER_AUTH_ERROR_CODES.INVALID_OLD_PASSWORD,
          message: "raw",
          httpStatus: 400,
        }),
      ),
    ).toBe("原密码错误，请核对后重试");
  });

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
