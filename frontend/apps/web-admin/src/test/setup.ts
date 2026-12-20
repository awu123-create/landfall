import { configureApiClient } from "@landfall/shared";
import { mockServer } from "@landfall/shared/mocks";
import { afterAll, afterEach, beforeAll, beforeEach } from "vitest";

const ADMIN_TOKEN_STORAGE_KEY = "landfall:admin:token";

beforeAll(() => {
  mockServer.listen({ onUnhandledRequest: "error" });
});

beforeEach(() => {
  configureApiClient({
    getToken: () => window.localStorage.getItem(ADMIN_TOKEN_STORAGE_KEY),
  });
});

afterEach(() => {
  mockServer.resetHandlers();
});

afterAll(() => {
  mockServer.close();
});
