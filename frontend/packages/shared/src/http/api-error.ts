export const AUTH_ERROR_CODES = {
  UNAUTHORIZED: 20001,
  FORBIDDEN: 20003,
  ACCOUNT_BANNED: 20004,
  SESSION_EXPIRED: 20006,
  ADMIN_ACCESS_DENIED: 20007,
} as const;

export interface ApiErrorOptions {
  code: number | null;
  message: string;
  httpStatus: number;
  traceId?: string;
  cause?: unknown;
}

export class ApiError extends Error {
  readonly code: number | null;
  readonly httpStatus: number;
  readonly traceId?: string;

  constructor(options: ApiErrorOptions) {
    super(options.message, { cause: options.cause });
    this.name = "ApiError";
    this.code = options.code;
    this.httpStatus = options.httpStatus;
    this.traceId = options.traceId;
  }
}

export function isApiError(error: unknown): error is ApiError {
  return error instanceof ApiError;
}
