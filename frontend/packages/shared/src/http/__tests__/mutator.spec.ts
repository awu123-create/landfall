import type { AxiosAdapter, AxiosResponseHeaders, InternalAxiosRequestConfig } from "axios";
import axios, { AxiosHeaders, CanceledError } from "axios";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { health, login, logout, search } from "../../api/generated";
import {
  getSearchMockHandler,
  getSearchResponseMock,
  mockServer,
  useMockHandlers,
} from "../../mocks";
import { AUTH_ERROR_CODES, ApiError, isApiError } from "../api-error";
import { configureApiClient, customInstance } from "../mutator";

function createMockAdapter(
  handler: (config: InternalAxiosRequestConfig) => {
    status: number;
    data: unknown;
    headers?: Record<string, string>;
  },
): AxiosAdapter {
  return async (config) => {
    const result = handler(config);
    const headers: AxiosResponseHeaders = new AxiosHeaders(result.headers);
    return {
      data: result.data,
      status: result.status,
      statusText: result.status === 200 ? "OK" : "ERROR",
      headers,
      config,
    };
  };
}

describe("@landfall/shared mutator", () => {
  beforeEach(() => {
    configureApiClient({
      getToken: () => null,
    });
  });

  it("unwraps ApiResponse data when HTTP 200 and code === 0", async () => {
    const adapter = createMockAdapter(() => ({
      status: 200,
      data: {
        code: 0,
        message: "ok",
        data: { status: "UP", timestamp: "2026-11-29T08:00:00Z" },
        traceId: "trace-ok-1",
      },
    }));

    const result = await customInstance<{ status: string; timestamp: string }>(
      { url: "/api/v1/public/health", method: "GET" },
      { adapter },
    );

    expect(result).toEqual({ status: "UP", timestamp: "2026-11-29T08:00:00Z" });
  });

  it("returns undefined for successful ApiResponse<Void> with null data", async () => {
    const adapter = createMockAdapter(() => ({
      status: 200,
      data: {
        code: 0,
        message: "ok",
        data: null,
        traceId: "trace-void-1",
      },
    }));

    const result = await customInstance<void>(
      { url: "/api/v1/auth/logout", method: "POST" },
      { adapter },
    );

    expect(result).toBeUndefined();
  });

  it("injects Bearer Authorization header when getToken returns a token", async () => {
    configureApiClient({
      getToken: () => "opaque-token-abc",
    });

    let capturedAuthHeader: unknown;
    const adapter = createMockAdapter((config) => {
      capturedAuthHeader = config.headers.get("Authorization");
      return {
        status: 200,
        data: { code: 0, message: "ok", data: { ok: true }, traceId: "trace-auth-1" },
      };
    });

    await customInstance<{ ok: boolean }>({ url: "/api/v1/auth/me", method: "GET" }, { adapter });

    expect(capturedAuthHeader).toBe("Bearer opaque-token-abc");
  });

  it("omits Authorization header when getToken returns null", async () => {
    let capturedAuthHeader: unknown;
    const adapter = createMockAdapter((config) => {
      capturedAuthHeader = config.headers.get("Authorization");
      return {
        status: 200,
        data: { code: 0, message: "ok", data: { ok: true }, traceId: "trace-anon-1" },
      };
    });

    await customInstance<{ ok: boolean }>(
      { url: "/api/v1/public/health", method: "GET" },
      { adapter },
    );

    expect(capturedAuthHeader).toBeUndefined();
  });

  it("throws typed ApiError preserving code, message, httpStatus, and traceId on business errors", async () => {
    const adapter = createMockAdapter(() => ({
      status: 400,
      data: {
        code: 30004,
        message: "内容包含敏感词",
        data: null,
        traceId: "trace-dfa-30004",
      },
    }));

    let caught: unknown;
    try {
      await customInstance({ url: "/api/v1/posts", method: "POST" }, { adapter });
    } catch (error) {
      caught = error;
    }

    expect(isApiError(caught)).toBe(true);
    expect(caught).toBeInstanceOf(ApiError);
    if (isApiError(caught)) {
      expect(caught.code).toBe(30004);
      expect(caught.message).toBe("内容包含敏感词");
      expect(caught.httpStatus).toBe(400);
      expect(caught.traceId).toBe("trace-dfa-30004");
    }
  });

  it("throws typed ApiError on 429 rate-limit business error (60001)", async () => {
    const adapter = createMockAdapter(() => ({
      status: 429,
      data: {
        code: 60001,
        message: "今日 AI 助手额度已用完",
        data: null,
        traceId: "trace-ai-60001",
      },
    }));

    await expect(
      customInstance({ url: "/api/v1/ai/assist", method: "POST" }, { adapter }),
    ).rejects.toMatchObject({
      name: "ApiError",
      code: 60001,
      message: "今日 AI 助手额度已用完",
      httpStatus: 429,
      traceId: "trace-ai-60001",
    });
  });

  it.each([
    [AUTH_ERROR_CODES.UNAUTHORIZED, "请先登录"],
    [AUTH_ERROR_CODES.SESSION_EXPIRED, "登录会话已失效，请重新登录"],
  ])("invokes onUnauthorized callback and rejects on HTTP 401 code %i", async (code, message) => {
    const onUnauthorized = vi.fn();
    configureApiClient({
      getToken: () => "expired-token",
      onUnauthorized,
    });

    const adapter = createMockAdapter(() => ({
      status: 401,
      data: {
        code,
        message,
        data: null,
        traceId: `trace-${code}`,
      },
    }));

    await expect(
      customInstance({ url: "/api/v1/auth/me", method: "GET" }, { adapter }),
    ).rejects.toMatchObject({
      code,
      message,
      httpStatus: 401,
      traceId: `trace-${code}`,
    });

    expect(onUnauthorized).toHaveBeenCalledTimes(1);
    expect(onUnauthorized.mock.calls[0]?.[0]).toMatchObject({
      code,
      httpStatus: 401,
      traceId: `trace-${code}`,
    });
  });

  it("ignores a late unauthorized response after the session token changes", async () => {
    let currentToken: string | null = "tok-old";
    const onUnauthorized = vi.fn();
    configureApiClient({
      getToken: () => currentToken,
      onUnauthorized,
    });

    const adapter = createMockAdapter(() => {
      currentToken = "tok-new";
      return {
        status: 401,
        data: {
          code: AUTH_ERROR_CODES.SESSION_EXPIRED,
          message: "登录会话已失效，请重新登录",
          data: null,
          traceId: "trace-stale-token",
        },
      };
    });

    await expect(
      customInstance({ url: "/api/v1/auth/me", method: "GET" }, { adapter }),
    ).rejects.toMatchObject({
      name: "ApiError",
      code: AUTH_ERROR_CODES.SESSION_EXPIRED,
      httpStatus: 401,
      traceId: "trace-stale-token",
    });
    expect(onUnauthorized).not.toHaveBeenCalled();
  });

  it.each([
    [AUTH_ERROR_CODES.FORBIDDEN, "无权执行该操作"],
    [AUTH_ERROR_CODES.ACCOUNT_BANNED, "账号已被封禁"],
    [AUTH_ERROR_CODES.ADMIN_ACCESS_DENIED, "无后台访问权限"],
  ])("invokes onForbidden callback and rejects on HTTP 403 code %i", async (code, message) => {
    const onForbidden = vi.fn();
    configureApiClient({
      getToken: () => "user-token",
      onForbidden,
    });

    const adapter = createMockAdapter(() => ({
      status: 403,
      data: {
        code,
        message,
        data: null,
        traceId: `trace-${code}`,
      },
    }));

    await expect(
      customInstance({ url: "/api/v1/admin/stats/overview", method: "GET" }, { adapter }),
    ).rejects.toMatchObject({
      code,
      message,
      httpStatus: 403,
      traceId: `trace-${code}`,
    });

    expect(onForbidden).toHaveBeenCalledTimes(1);
    expect(onForbidden.mock.calls[0]?.[0]).toMatchObject({
      code,
      httpStatus: 403,
    });
  });

  it("throws ApiError loudly when HTTP 200 body does not match ApiResponse envelope", async () => {
    const adapter = createMockAdapter(() => ({
      status: 200,
      data: "<html>unexpected gateway page</html>",
      headers: { "x-trace-id": "trace-broken-gateway" },
    }));

    await expect(
      customInstance({ url: "/api/v1/public/health", method: "GET" }, { adapter }),
    ).rejects.toMatchObject({
      name: "ApiError",
      code: null,
      httpStatus: 200,
      traceId: "trace-broken-gateway",
    });
  });

  it("integrates Orval-generated functions with mutator unwrapping end-to-end", async () => {
    const healthAdapter = createMockAdapter(() => ({
      status: 200,
      data: {
        code: 0,
        message: "ok",
        data: { status: "UP", timestamp: "2026-11-29T08:00:00Z" },
        traceId: "trace-gen-health",
      },
    }));
    const healthResp = await health({ adapter: healthAdapter });
    expect(healthResp.status).toBe("UP");

    const loginAdapter = createMockAdapter((config) => {
      expect(config.url).toBe("/api/v1/auth/login");
      expect(config.method?.toUpperCase()).toBe("POST");
      return {
        status: 200,
        data: {
          code: 0,
          message: "ok",
          data: {
            token: "opaque-generated-token",
            user: {
              userId: "01950000-0000-7000-8000-000000000001",
              username: "admin",
              email: "admin@landfall.local",
              nickname: "系统管理员",
              bio: "",
              status: "NORMAL",
              roles: ["ROLE_ADMIN"],
              permissions: ["admin:access"],
            },
          },
          traceId: "trace-gen-login",
        },
      };
    });
    const loginResp = await login(
      {
        account: "admin",
        // detect-secrets Secret Keyword 误报：纯内存单测桩入参，非真实口令。
        password: "test-password", // pragma: allowlist secret
      },
      { adapter: loginAdapter },
    );
    expect(loginResp.token).toBe("opaque-generated-token");
    expect(loginResp.user.roles).toContain("ROLE_ADMIN");

    const logoutAdapter = createMockAdapter(() => ({
      status: 200,
      data: { code: 0, message: "ok", data: null, traceId: "trace-gen-logout" },
    }));
    expect(await logout({ adapter: logoutAdapter })).toBeUndefined();
  });

  it("rethrows axios request cancellations untouched without classifying as ApiError", async () => {
    const adapter: AxiosAdapter = async () => {
      throw new CanceledError("canceled");
    };

    let caught: unknown;
    try {
      await customInstance({ url: "/api/v1/public/health", method: "GET" }, { adapter });
    } catch (error) {
      caught = error;
    }

    expect(axios.isCancel(caught)).toBe(true);
    expect(isApiError(caught)).toBe(false);
  });

  it("merges headers case-insensitively without duplicate Content-Type keys", async () => {
    let capturedContentType: unknown;
    const adapter = createMockAdapter((config) => {
      capturedContentType = config.headers.get("Content-Type");
      return {
        status: 200,
        data: { code: 0, message: "ok", data: { ok: true }, traceId: "trace-hdr" },
      };
    });

    await customInstance(
      {
        url: "/api/v1/media/upload",
        method: "POST",
        headers: { "Content-Type": "application/json" },
      },
      {
        headers: { "content-type": "multipart/form-data" },
        adapter,
      },
    );

    expect(capturedContentType).toBe("multipart/form-data");
  });

  it("serializes array query parameters without brackets (?tagIds=a&tagIds=b) over real MSW HTTP interception", async () => {
    mockServer.listen({ onUnhandledRequest: "error" });
    try {
      let rawQuery = "";
      let parsedTagIds: string[] = [];
      useMockHandlers(
        getSearchMockHandler(({ request }) => {
          const url = new URL(request.url);
          rawQuery = url.search;
          parsedTagIds = url.searchParams.getAll("tagIds");
          return getSearchResponseMock({
            items: [],
            page: 1,
            pageSize: 20,
            total: 0,
            hasMore: false,
          });
        }),
      );

      const page = await search(
        {
          tagIds: ["01950000-0000-7000-8000-000000000011", "01950000-0000-7000-8000-000000000022"],
        },
        { baseURL: "http://localhost:5173" },
      );

      expect(page.items).toEqual([]);
      expect(rawQuery).toBe(
        "?tagIds=01950000-0000-7000-8000-000000000011&tagIds=01950000-0000-7000-8000-000000000022",
      );
      expect(parsedTagIds).toEqual([
        "01950000-0000-7000-8000-000000000011",
        "01950000-0000-7000-8000-000000000022",
      ]);
    } finally {
      mockServer.resetHandlers();
      mockServer.close();
    }
  });
});
