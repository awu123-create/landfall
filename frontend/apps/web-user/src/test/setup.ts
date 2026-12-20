import { configureApiClient } from "@landfall/shared";
import { mockServer } from "@landfall/shared/mocks";
import { afterAll, afterEach, beforeAll, beforeEach } from "vitest";
import { USER_TOKEN_STORAGE_KEY } from "@/stores/auth-session";

beforeAll(() => {
  mockServer.listen({ onUnhandledRequest: "error" });
});

beforeEach(() => {
  configureApiClient({
    getToken: () => window.localStorage.getItem(USER_TOKEN_STORAGE_KEY),
  });
});

afterEach(() => {
  mockServer.resetHandlers();
});

afterAll(() => {
  mockServer.close();
});
