import {
  AUTH_ERROR_CODES,
  isApiError,
  type ChangePasswordReq,
  type LoginReq,
  type RegisterReq,
} from "@landfall/shared";

const USERNAME_PATTERN = /^[A-Za-z0-9_]{3,32}$/;
const EMAIL_PATTERN = /^[^\s@]+@[^\s@]+\.[^\s@]+$/;
const MAX_ACCOUNT_LENGTH = 128;
const MAX_EMAIL_LENGTH = 128;
const MIN_PASSWORD_LENGTH = 8;
const MAX_PASSWORD_LENGTH = 64;
const MAX_NICKNAME_LENGTH = 64;

export const USER_AUTH_ERROR_CODES = {
  USERNAME_ALREADY_EXISTS: 20101,
  EMAIL_ALREADY_EXISTS: 20102,
  INVALID_CREDENTIALS: 20103,
  INVALID_OLD_PASSWORD: 20104,
} as const;

const AUTH_BUSINESS_ERROR_MESSAGES: Record<number, string> = {
  [USER_AUTH_ERROR_CODES.USERNAME_ALREADY_EXISTS]: "该用户名已被占用，请更换用户名",
  [USER_AUTH_ERROR_CODES.EMAIL_ALREADY_EXISTS]: "该邮箱已被注册，可直接登录或更换邮箱",
  [USER_AUTH_ERROR_CODES.INVALID_CREDENTIALS]: "账号或密码错误，请检查后重试",
  [USER_AUTH_ERROR_CODES.INVALID_OLD_PASSWORD]: "原密码错误，请核对后重试",
  [AUTH_ERROR_CODES.ACCOUNT_BANNED]: "该账号已被封禁，暂无法登录",
  [AUTH_ERROR_CODES.SESSION_EXPIRED]: "登录会话已失效，请重新登录",
  [AUTH_ERROR_CODES.UNAUTHORIZED]: "请先登录后再继续操作",
};

export interface LoginFormInput {
  account: string;
  password: string;
}

export interface RegisterFormInput {
  username: string;
  email: string;
  password: string;
  confirmPassword: string;
  nickname: string;
}

export interface ChangePasswordFormInput {
  oldPassword: string;
  newPassword: string;
  confirmNewPassword: string;
}

export type LoginFieldErrors = Partial<Record<keyof LoginFormInput, string>>;
export type RegisterFieldErrors = Partial<Record<keyof RegisterFormInput, string>>;
export type ChangePasswordFieldErrors = Partial<Record<keyof ChangePasswordFormInput, string>>;

export type ValidationResult<TData, TErrors> =
  | { ok: true; data: TData }
  | { ok: false; errors: TErrors };

export function validateLoginForm(
  input: LoginFormInput,
): ValidationResult<LoginReq, LoginFieldErrors> {
  const errors: LoginFieldErrors = {};
  const account = input.account.trim();
  const password = input.password;

  if (!account) {
    errors.account = "请输入用户名或邮箱";
  } else if (account.length > MAX_ACCOUNT_LENGTH) {
    errors.account = `账号长度不能超过 ${MAX_ACCOUNT_LENGTH} 位`;
  }

  if (password.trim().length === 0) {
    errors.password = "请输入登录密码";
  } else if (password.length > MAX_PASSWORD_LENGTH) {
    errors.password = `密码长度不能超过 ${MAX_PASSWORD_LENGTH} 位`;
  }

  if (Object.keys(errors).length > 0) {
    return { ok: false, errors };
  }

  return {
    ok: true,
    data: { account, password },
  };
}

export function validateRegisterForm(
  input: RegisterFormInput,
): ValidationResult<RegisterReq, RegisterFieldErrors> {
  const errors: RegisterFieldErrors = {};
  const username = input.username.trim();
  const email = input.email.trim();
  const password = input.password;
  const nickname = input.nickname.trim();

  if (!username) {
    errors.username = "请输入用户名";
  } else if (!USERNAME_PATTERN.test(username)) {
    errors.username = "用户名需为 3~32 位字母、数字或下划线";
  }

  if (!email) {
    errors.email = "请输入邮箱地址";
  } else if (email.length > MAX_EMAIL_LENGTH || !EMAIL_PATTERN.test(email)) {
    errors.email = "请输入正确的邮箱地址";
  }

  if (password.trim().length === 0) {
    errors.password = "请输入登录密码";
  } else if (password.length < MIN_PASSWORD_LENGTH || password.length > MAX_PASSWORD_LENGTH) {
    errors.password = `密码长度需在 ${MIN_PASSWORD_LENGTH}~${MAX_PASSWORD_LENGTH} 位之间`;
  }

  if (input.confirmPassword.trim().length === 0) {
    errors.confirmPassword = "请再次输入密码";
  } else if (input.confirmPassword !== password) {
    errors.confirmPassword = "两次输入的密码不一致";
  }

  if (nickname.length > MAX_NICKNAME_LENGTH) {
    errors.nickname = `昵称长度不能超过 ${MAX_NICKNAME_LENGTH} 位`;
  }

  if (Object.keys(errors).length > 0) {
    return { ok: false, errors };
  }

  return {
    ok: true,
    data: {
      username,
      email,
      password,
      nickname: nickname.length > 0 ? nickname : undefined,
    },
  };
}

export function validateChangePasswordForm(
  input: ChangePasswordFormInput,
): ValidationResult<ChangePasswordReq, ChangePasswordFieldErrors> {
  const errors: ChangePasswordFieldErrors = {};
  const { oldPassword, newPassword, confirmNewPassword } = input;

  if (oldPassword.trim().length === 0) {
    errors.oldPassword = "请输入原密码";
  } else if (oldPassword.length > MAX_PASSWORD_LENGTH) {
    errors.oldPassword = `原密码长度不能超过 ${MAX_PASSWORD_LENGTH} 位`;
  }

  if (newPassword.trim().length === 0) {
    errors.newPassword = "请输入新密码";
  } else if (newPassword.length < MIN_PASSWORD_LENGTH || newPassword.length > MAX_PASSWORD_LENGTH) {
    errors.newPassword = `新密码长度需在 ${MIN_PASSWORD_LENGTH}~${MAX_PASSWORD_LENGTH} 位之间`;
  } else if (newPassword === oldPassword) {
    errors.newPassword = "新密码不能与原密码相同";
  }

  if (confirmNewPassword.trim().length === 0) {
    errors.confirmNewPassword = "请再次输入新密码";
  } else if (confirmNewPassword !== newPassword) {
    errors.confirmNewPassword = "两次输入的新密码不一致";
  }

  if (Object.keys(errors).length > 0) {
    return { ok: false, errors };
  }

  return {
    ok: true,
    data: { oldPassword, newPassword },
  };
}

export function formatAuthError(error: unknown): string {
  if (!isApiError(error)) {
    return "请求失败，请检查网络连接后重试";
  }

  const mappedMessage = error.code !== null ? AUTH_BUSINESS_ERROR_MESSAGES[error.code] : undefined;
  if (mappedMessage) {
    return mappedMessage;
  }

  if (error.httpStatus >= 500 && error.traceId) {
    return `${error.message}（traceId: ${error.traceId}）`;
  }

  return error.message;
}
