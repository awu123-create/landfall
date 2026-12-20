import type { RequestHandler } from "msw";
import { setupServer } from "msw/node";
import { withEnvelope } from "./envelope";
import { generatedHandlers } from "./generated-handlers";

export const mockServer = setupServer(
  withEnvelope({
    overrides: [],
    generated: generatedHandlers,
  }),
);

/**
 * 在单个测试或 `beforeEach` 中注册带 `ApiResponse` 信封的覆盖 Handler。
 * 未命中的 `/api/v1/*` 请求会按注册栈顺序继续向更早的 `useMockHandlers` 及底层 Orval 默认 Handler 回退，
 * `afterEach(() => mockServer.resetHandlers())` 自动清空全部用例级覆盖。
 */
export function useMockHandlers(...overrides: RequestHandler[]): void {
  mockServer.use(
    withEnvelope({
      overrides,
    }),
  );
}
