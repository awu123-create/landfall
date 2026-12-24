import axios, { AxiosHeaders, type AxiosRequestConfig, type AxiosResponse } from "axios";
import { AUTH_ERROR_CODES, ApiError } from "./api-error";

export interface ApiClientHooks {
  getToken: () => string | null;
  onUnauthorized?: (error: ApiError) => void;
  onForbidden?: (error: ApiError) => void;
}

interface ApiResponseEnvelope {
  code: number;
  message: string;
  data?: unknown;
  traceId?: string;
}

const REQUEST_TIMEOUT_MS = 15_000;

let activeHooks: ApiClientHooks = {
  getToken: () => null,
};

const httpClient = axios.create({
  timeout: REQUEST_TIMEOUT_MS,
  paramsSerializer: {
    indexes: null,
  },
});

httpClient.interceptors.request.use((config) => {
  const token = activeHooks.getToken()?.trim();
  if (token) {
    const headers = AxiosHeaders.from(config.headers);
    if (!headers.has("Authorization")) {
      headers.set("Authorization", `Bearer ${token}`);
    }
    config.headers = headers;
  }
  return config;
});

export function configureApiClient(hooks: ApiClientHooks): void {
  activeHooks = hooks;
}

function isApiResponseEnvelope(payload: unknown): payload is ApiResponseEnvelope {
  return (
    typeof payload === "object" &&
    payload !== null &&
    "code" in payload &&
    "message" in payload &&
    typeof payload.code === "number" &&
    typeof payload.message === "string"
  );
}

function extractTraceId(
  response: AxiosResponse<unknown>,
  envelope?: ApiResponseEnvelope,
): string | undefined {
  if (envelope && typeof envelope.traceId === "string" && envelope.traceId.length > 0) {
    return envelope.traceId;
  }
  const rawHeaders = response.headers;
  if (rawHeaders instanceof AxiosHeaders) {
    const value = rawHeaders.get("x-trace-id");
    return typeof value === "string" && value.length > 0 ? value : undefined;
  }
  if (typeof rawHeaders === "object" && rawHeaders !== null && "x-trace-id" in rawHeaders) {
    const value = rawHeaders["x-trace-id"];
    return typeof value === "string" && value.length > 0 ? value : undefined;
  }
  return undefined;
}

function dispatchAuthHooks(error: ApiError, tokenAtRequest: string | null): void {
  if (activeHooks.getToken() !== tokenAtRequest) {
    return;
  }
  if (
    error.httpStatus === 401 ||
    error.code === AUTH_ERROR_CODES.UNAUTHORIZED ||
    error.code === AUTH_ERROR_CODES.SESSION_EXPIRED
  ) {
    activeHooks.onUnauthorized?.(error);
    return;
  }
  if (
    error.httpStatus === 403 ||
    error.code === AUTH_ERROR_CODES.FORBIDDEN ||
    error.code === AUTH_ERROR_CODES.ACCOUNT_BANNED ||
    error.code === AUTH_ERROR_CODES.ADMIN_ACCESS_DENIED
  ) {
    activeHooks.onForbidden?.(error);
  }
}

function createErrorFromResponse(response: AxiosResponse<unknown>, cause?: unknown): ApiError {
  const payload = response.data;
  if (isApiResponseEnvelope(payload)) {
    return new ApiError({
      code: payload.code,
      message: payload.message,
      httpStatus: response.status,
      traceId: extractTraceId(response, payload),
      cause,
    });
  }
  return new ApiError({
    code: null,
    message: `服务端响应异常（HTTP ${response.status}）`,
    httpStatus: response.status,
    traceId: extractTraceId(response),
    cause,
  });
}

function normalizeTransportError(error: unknown): ApiError {
  if (axios.isAxiosError(error)) {
    if (error.response) {
      return createErrorFromResponse(error.response, error);
    }
    const isTimeout = error.code === "ECONNABORTED";
    return new ApiError({
      code: null,
      message: isTimeout ? "请求超时，请稍后重试" : "网络连接异常，请检查后端服务是否可用",
      httpStatus: 0,
      cause: error,
    });
  }
  return new ApiError({
    code: null,
    message: error instanceof Error ? error.message : "未知请求异常",
    httpStatus: 0,
    cause: error,
  });
}

function mergeHeaders(
  base?: AxiosRequestConfig["headers"],
  override?: AxiosRequestConfig["headers"],
): AxiosHeaders {
  const merged = new AxiosHeaders();
  for (const source of [base, override]) {
    if (!source) {
      continue;
    }
    if (source instanceof AxiosHeaders) {
      merged.set(source);
    } else {
      for (const [key, value] of Object.entries(source)) {
        if (value !== undefined) {
          merged.set(key, value);
        }
      }
    }
  }
  return merged;
}

export async function customInstance<T>(
  config: AxiosRequestConfig,
  options?: AxiosRequestConfig,
): Promise<T> {
  const tokenAtRequest = activeHooks.getToken();
  const mergedHeaders = mergeHeaders(config.headers, options?.headers);

  let response: AxiosResponse<unknown>;
  try {
    response = await httpClient.request<unknown>({
      ...config,
      ...options,
      headers: mergedHeaders,
    });
  } catch (error) {
    if (axios.isCancel(error)) {
      throw error;
    }
    const apiError = normalizeTransportError(error);
    dispatchAuthHooks(apiError, tokenAtRequest);
    throw apiError;
  }

  if (!isApiResponseEnvelope(response.data)) {
    throw new ApiError({
      code: null,
      message: "服务端响应格式异常",
      httpStatus: response.status,
      traceId: extractTraceId(response),
    });
  }

  if (response.data.code !== 0) {
    const bizError = createErrorFromResponse(response);
    dispatchAuthHooks(bizError, tokenAtRequest);
    throw bizError;
  }

  return (response.data.data ?? undefined) as T;
}
