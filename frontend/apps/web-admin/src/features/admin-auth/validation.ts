import { AUTH_ERROR_CODES, isApiError, type LoginReq } from "@landfall/shared";

const MAX_ACCOUNT_LENGTH = 128;
const MAX_PASSWORD_LENGTH = 64;

/** 账号或密码错误（与 `AuthenticationService` 的登录失败业务码一致）。 */
const INVALID_CREDENTIALS_CODE = 20103;

const ADMIN_LOGIN_ERROR_MESSAGES: Record<number, string> = {
  [AUTH_ERROR_CODES.UNAUTHORIZED]: "请先登录后再进入管理后台",
  [AUTH_ERROR_CODES.FORBIDDEN]: "该账号没有后台访问权限，请使用管理员账号登录",
  [AUTH_ERROR_CODES.ACCOUNT_BANNED]: "该账号已被封禁，无法登录管理后台",
  [AUTH_ERROR_CODES.SESSION_EXPIRED]: "登录会话已失效，请重新登录",
  [AUTH_ERROR_CODES.ADMIN_ACCESS_DENIED]: "该账号没有后台访问权限，请使用管理员账号登录",
  [INVALID_CREDENTIALS_CODE]: "账号或密码错误，请检查后重试",
};

export interface AdminLoginFormInput {
  account: string;
  password: string;
}

export type AdminLoginFieldErrors = Partial<Record<keyof AdminLoginFormInput, string>>;

export type AdminLoginValidation =
  | { ok: true; data: LoginReq }
  | { ok: false; errors: AdminLoginFieldErrors };

export function validateAdminLoginForm(input: AdminLoginFormInput): AdminLoginValidation {
  const errors: AdminLoginFieldErrors = {};
  const account = input.account.trim();

  if (!account) {
    errors.account = "请输入管理员用户名或邮箱";
  } else if (account.length > MAX_ACCOUNT_LENGTH) {
    errors.account = `账号长度不能超过 ${MAX_ACCOUNT_LENGTH} 位`;
  }

  if (input.password.trim().length === 0) {
    errors.password = "请输入登录密码";
  } else if (input.password.length > MAX_PASSWORD_LENGTH) {
    errors.password = `密码长度不能超过 ${MAX_PASSWORD_LENGTH} 位`;
  }

  if (Object.keys(errors).length > 0) {
    return { ok: false, errors };
  }
  return { ok: true, data: { account, password: input.password } };
}

export function formatAdminLoginError(error: unknown): string {
  if (!isApiError(error)) {
    return "登录失败，请稍后重试";
  }

  const mappedMessage = error.code === null ? undefined : ADMIN_LOGIN_ERROR_MESSAGES[error.code];
  if (mappedMessage) {
    return mappedMessage;
  }

  if (error.httpStatus >= 500 && error.traceId) {
    return `${error.message}（traceId: ${error.traceId}）`;
  }
  return error.message;
}
