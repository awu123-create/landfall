import { http, type RequestHandler } from "msw";
import { ENVELOPED_HEADER, mockSuccess, mockVoidSuccess } from "./response";

export interface MockHandlerSet {
  /** 手写或单测局部覆盖的 Handler；优先于同路由的生成默认 Handler。 */
  overrides: RequestHandler[];
  /** Orval 按契约生成的默认 Handler 集合；局部叠加时可省略以继续向底层回退。 */
  generated?: RequestHandler[];
}

interface TrackableHandler {
  options?: {
    once?: boolean;
  };
  isUsed?: boolean;
}

export function resolveMockHandlers({
  overrides,
  generated = [],
}: MockHandlerSet): RequestHandler[] {
  const overriddenRoutes = new Set(overrides.map((handler) => handler.info.header));
  return [
    ...overrides,
    ...generated.filter((handler) => !overriddenRoutes.has(handler.info.header)),
  ];
}

function hasJsonBody(response: Response): boolean {
  return (
    response.status !== 204 &&
    response.body !== null &&
    (response.headers.get("content-type") ?? "").includes("application/json")
  );
}

/**
 * 为 Orval 生成的裸模型响应自动补齐 Landfall `ApiResponse<T>` 信封：
 * - 2xx JSON 响应包为 `{ code: 0, message: "OK", data, traceId }`；
 * - `ApiResponseVoid` 转换出的空体 200 自动补齐 `{ code: 0, message: "OK", data: null, traceId }`；
 * - 204、非 JSON 响应、已显式包装信封的响应及 4xx/5xx 错误响应原样透传；
 * - 未命中任何 Handler 时返回 `undefined`，交由后续 MSW Handler 或 `onUnhandledRequest` 处理。
 */
export function withEnvelope(handlerSet: MockHandlerSet): RequestHandler {
  const handlers = resolveMockHandlers(handlerSet);

  return http.all("*/api/v1/*", async ({ request, requestId }) => {
    for (const handler of handlers) {
      const trackable = handler as unknown as TrackableHandler;
      if (trackable.options?.once && trackable.isUsed) {
        continue;
      }

      const result = await handler.run({ request, requestId });
      if (!result?.response) {
        continue;
      }

      if (trackable.options?.once) {
        trackable.isUsed = true;
      }

      const { response } = result;
      if (
        !response.ok ||
        response.status === 204 ||
        response.headers.get(ENVELOPED_HEADER) === "1"
      ) {
        return response;
      }

      if (hasJsonBody(response)) {
        return mockSuccess(await response.json(), response.status);
      }

      if (response.status === 200 && response.body === null) {
        return mockVoidSuccess(200);
      }

      return response;
    }

    return undefined;
  });
}
