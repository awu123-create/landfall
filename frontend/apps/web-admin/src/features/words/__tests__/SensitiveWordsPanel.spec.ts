import {
  AUTH_ERROR_CODES,
  type PageResultSensitiveWordResp,
  type SensitiveWordCheckResp,
  type SensitiveWordResp,
} from "@landfall/shared";
import {
  getCheckSensitiveTextMockHandler,
  getCreateSensitiveWordMockHandler,
  getDeleteSensitiveWordMockHandler,
  getListSensitiveWordsMockHandler,
  getUpdateSensitiveWordMockHandler,
  mockError,
  useMockHandlers,
} from "@landfall/shared/mocks";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { cleanup, fireEvent, render, waitFor } from "@testing-library/vue";
import { http } from "msw";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { createMemoryHistory, createRouter } from "vue-router";
import SensitiveWordsPanel from "../SensitiveWordsPanel.vue";

const listSensitiveWordsMock = vi.fn<() => Promise<PageResultSensitiveWordResp>>();
const createSensitiveWordMock = vi.fn<() => Promise<SensitiveWordResp>>();
const updateSensitiveWordMock = vi.fn<() => Promise<SensitiveWordResp>>();
const deleteSensitiveWordMock = vi.fn<() => Promise<void>>();
const checkSensitiveTextMock = vi.fn<() => Promise<SensitiveWordCheckResp>>();

function createWord(overrides: Partial<SensitiveWordResp> = {}): SensitiveWordResp {
  return {
    wordId: "019ac0d6-d400-7000-8000-000000000901",
    word: "违禁广告",
    level: "HIGH",
    category: "ILLEGAL",
    enabled: true,
    createdAt: "2026-12-08T06:00:00Z",
    updatedAt: "2026-12-08T06:00:00Z",
    ...overrides,
  };
}

function createPage(items: SensitiveWordResp[]): PageResultSensitiveWordResp {
  return {
    items,
    page: 1,
    pageSize: 20,
    total: items.length,
    hasMore: false,
  };
}

async function renderPanel(initialPath = "/words") {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [{ path: "/words", component: SensitiveWordsPanel }],
  });
  await router.push(initialPath);
  await router.isReady();

  const queryClient = new QueryClient({
    defaultOptions: {
      queries: { retry: false },
    },
  });

  const result = render(SensitiveWordsPanel, {
    global: {
      plugins: [[VueQueryPlugin, { queryClient }], router],
    },
  });
  return { ...result, router };
}

describe("SensitiveWordsPanel", () => {
  afterEach(cleanup);

  beforeEach(() => {
    listSensitiveWordsMock.mockReset();
    createSensitiveWordMock.mockReset();
    updateSensitiveWordMock.mockReset();
    deleteSensitiveWordMock.mockReset();
    checkSensitiveTextMock.mockReset();
    useMockHandlers(
      getListSensitiveWordsMockHandler(() => listSensitiveWordsMock()),
      getCreateSensitiveWordMockHandler(() => createSensitiveWordMock()),
      getUpdateSensitiveWordMockHandler(() => updateSensitiveWordMock()),
      getDeleteSensitiveWordMockHandler(() => deleteSensitiveWordMock()),
      getCheckSensitiveTextMockHandler(() => checkSensitiveTextMock()),
    );
  });

  it("renders word list, toggles status, deletes entry, and runs live DFA text check", async () => {
    const word = createWord();
    listSensitiveWordsMock
      .mockResolvedValueOnce(createPage([word]))
      .mockResolvedValueOnce(createPage([createWord({ enabled: false })]))
      .mockResolvedValueOnce(createPage([]));
    updateSensitiveWordMock.mockResolvedValueOnce(createWord({ enabled: false }));
    deleteSensitiveWordMock.mockResolvedValueOnce(undefined);
    checkSensitiveTextMock.mockResolvedValueOnce({
      hit: true,
      highestLevel: "HIGH",
      matches: [{ word: "违禁广告", level: "HIGH" }],
    });

    const { findByText, getByLabelText, getByRole } = await renderPanel();

    expect(await findByText("违禁广告")).toBeTruthy();
    expect(getByRole("table", { name: "敏感词库列表" })).toBeTruthy();

    await fireEvent.update(getByLabelText("待检测文本"), "这里有违禁广告");
    await fireEvent.click(getByRole("button", { name: "立即检测" }));
    expect(await findByText(/命中词：违禁广告/)).toBeTruthy();

    await fireEvent.click(getByRole("button", { name: "停用敏感词 违禁广告" }));
    expect(await findByText("已停用")).toBeTruthy();
    await waitFor(() => {
      expect(getByRole("button", { name: "启用敏感词 违禁广告" })).toHaveProperty(
        "disabled",
        false,
      );
    });

    await fireEvent.click(getByRole("button", { name: "删除敏感词 违禁广告" }));
    await waitFor(() => expect(deleteSensitiveWordMock).toHaveBeenCalled());
    await waitFor(() => expect(listSensitiveWordsMock).toHaveBeenCalledTimes(3));
    expect(await findByText(/当前条件下暂无敏感词/)).toBeTruthy();
  });

  it("shows forbidden alert with traceId when admin lacks admin:word:manage permission", async () => {
    useMockHandlers(
      http.get("*/api/v1/admin/sensitive-words", () =>
        mockError(403, AUTH_ERROR_CODES.FORBIDDEN, "无权执行该操作", "trace-word-403"),
      ),
    );

    const { findByRole } = await renderPanel();
    const alert = await findByRole("alert");
    expect(alert.textContent).toContain("无权管理敏感词库");
    expect(alert.textContent).toContain("trace-word-403");
  });

  it("切换级别或启用状态会丢弃未提交的关键词草稿，外部路由变化仍同步输入框", async () => {
    listSensitiveWordsMock.mockResolvedValue(createPage([createWord()]));

    const { findByLabelText, findByRole, router } = await renderPanel("/words?keyword=已生效");
    const keywordInput = (await findByLabelText("关键词")) as HTMLInputElement;
    expect(keywordInput.value).toBe("已生效");

    await fireEvent.update(keywordInput, "未提交关键词");
    expect(keywordInput.value).toBe("未提交关键词");
    await fireEvent.change(await findByRole("combobox", { name: "敏感级别" }), {
      target: { value: "HIGH" },
    });

    await waitFor(() => expect(router.currentRoute.value.query.level).toBe("HIGH"));
    expect(keywordInput.value).toBe("已生效");

    await fireEvent.update(keywordInput, "另一份草稿");
    expect(keywordInput.value).toBe("另一份草稿");
    await fireEvent.change(await findByRole("combobox", { name: "启用状态" }), {
      target: { value: "true" },
    });

    await waitFor(() => expect(router.currentRoute.value.query.enabled).toBe("true"));
    expect(keywordInput.value).toBe("已生效");

    await router.push("/words?keyword=外部路由");
    await waitFor(() => expect(keywordInput.value).toBe("外部路由"));
  });
});
