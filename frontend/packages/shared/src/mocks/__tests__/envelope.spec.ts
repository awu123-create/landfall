import { HttpResponse, http } from "msw";
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it } from "vitest";
import {
  health,
  listRoles,
  listUsers,
  logout,
  replaceUserRoles,
  search,
} from "../../api/generated";
import { configureApiClient } from "../../http/mutator";
import {
  getListRolesMockHandler,
  getListRolesResponseMock,
  getListUsersMockHandler,
  getListUsersResponseMock,
  getReplaceUserRolesMockHandler,
  getSearchMockHandler,
  getSearchResponseMock,
  mockError,
  mockServer,
  mockTraceId,
  resolveMockHandlers,
  useMockHandlers,
  withEnvelope,
} from "../index";

describe("@landfall/shared/mocks Orval MSW + withEnvelope", () => {
  beforeAll(() => {
    mockServer.listen({ onUnhandledRequest: "error" });
  });

  beforeEach(() => {
    configureApiClient({
      getToken: () => null,
    });
  });

  afterEach(() => {
    mockServer.resetHandlers();
  });

  afterAll(() => {
    mockServer.close();
  });

  it("replaces generated handlers for overridden routes without duplicating entries", () => {
    const override = getListRolesMockHandler([]);
    const generated = [getListRolesMockHandler(), getListUsersMockHandler()];

    const resolved = resolveMockHandlers({ overrides: [override], generated });

    expect(resolved).toHaveLength(2);
    expect(resolved[0]).toBe(override);
  });

  it("wraps Orval-generated 2xx JSON and ApiResponseVoid empty 200 responses for mutator unwrapping", async () => {
    const healthResp = await health({ baseURL: "http://localhost:5173" });
    expect(typeof healthResp.status).toBe("string");

    await expect(logout({ baseURL: "http://localhost:5173" })).resolves.toBeUndefined();
  });

  it("stacks beforeEach and per-test useMockHandlers overrides cleanly and passes mockError through", async () => {
    const baselineUsers = getListUsersResponseMock({
      items: [],
      page: 1,
      pageSize: 10,
      total: 0,
      hasMore: false,
    });
    const customRoles = getListRolesResponseMock();

    useMockHandlers(getListUsersMockHandler(baselineUsers));
    useMockHandlers(
      getListRolesMockHandler(customRoles),
      http.put("*/api/v1/admin/users/:userId/roles", () =>
        mockError(409, 40900, "角色绑定已变化", "trace-role-409"),
      ),
    );

    const usersResp = await listUsers(undefined, { baseURL: "http://localhost:5174" });
    expect(usersResp.total).toBe(0);

    const rolesResp = await listRoles({ baseURL: "http://localhost:5174" });
    expect(rolesResp).toEqual(customRoles);

    await expect(
      replaceUserRoles(
        "019ac0d6-d400-7000-8000-000000000402",
        { roleIds: [] },
        { baseURL: "http://localhost:5174" },
      ),
    ).rejects.toMatchObject({
      code: 40900,
      message: "角色绑定已变化",
      httpStatus: 409,
      traceId: "trace-role-409",
    });

    useMockHandlers(getReplaceUserRolesMockHandler());
    await expect(
      replaceUserRoles(
        "019ac0d6-d400-7000-8000-000000000402",
        { roleIds: [] },
        { baseURL: "http://localhost:5174" },
      ),
    ).resolves.toBeUndefined();
  });

  it("leaves 204 and non-JSON responses untouched", async () => {
    mockServer.use(
      withEnvelope({
        overrides: [
          http.delete("*/api/v1/probe/no-content", () => new HttpResponse(null, { status: 204 })),
          http.get("*/api/v1/probe/m3u8", () => HttpResponse.text("#EXTM3U")),
          http.get("*/api/v1/probe/json", () => HttpResponse.json({ ok: true })),
        ],
      }),
    );

    const empty = await fetch("http://localhost:5173/api/v1/probe/no-content", {
      method: "DELETE",
    });
    expect(empty.status).toBe(204);
    expect(await empty.text()).toBe("");

    const m3u8 = await fetch("http://localhost:5173/api/v1/probe/m3u8");
    expect(m3u8.status).toBe(200);
    expect(await m3u8.text()).toBe("#EXTM3U");

    const wrapped = await fetch("http://localhost:5173/api/v1/probe/json");
    expect(await wrapped.json()).toEqual({
      code: 0,
      message: "OK",
      data: { ok: true },
      traceId: mockTraceId,
    });
  });

  it("serializes multi-tag search query as repeated ?tagIds=a&tagIds=b and matches MSW route", async () => {
    let capturedSearch = "";
    let capturedTagIds: string[] = [];

    useMockHandlers(
      getSearchMockHandler(({ request }) => {
        const url = new URL(request.url);
        capturedSearch = url.search;
        capturedTagIds = url.searchParams.getAll("tagIds");
        return getSearchResponseMock({
          items: [],
          total: 0,
          hasMore: false,
          page: 1,
          pageSize: 20,
        });
      }),
    );

    const result = await search(
      {
        tagIds: ["tag-alpha", "tag-beta"],
        keyword: "island",
      },
      { baseURL: "http://localhost:5173" },
    );

    expect(result.total).toBe(0);
    expect(capturedSearch).toBe("?tagIds=tag-alpha&tagIds=tag-beta&keyword=island");
    expect(capturedSearch).not.toContain("tagIds%5B%5D");
    expect(capturedSearch).not.toContain("tagIds[]");
    expect(capturedTagIds).toEqual(["tag-alpha", "tag-beta"]);
  });
});
