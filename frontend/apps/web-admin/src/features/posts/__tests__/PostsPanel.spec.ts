import {
  type AuthUserResp,
  type PageResultPostAdminSummary,
  type PostAdminSummary,
} from "@landfall/shared";
import {
  getDeletePost1MockHandler,
  getListPostsMockHandler,
  getRestorePostMockHandler,
  getTakedownPostMockHandler,
  useMockHandlers,
} from "@landfall/shared/mocks";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { cleanup, fireEvent, render, waitFor } from "@testing-library/vue";
import { createPinia, setActivePinia } from "pinia";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { createMemoryHistory, createRouter } from "vue-router";
import { useAdminSessionStore } from "@/stores/admin-session";
import PostsPanel from "../PostsPanel.vue";

const listPostsMock = vi.fn<() => Promise<PageResultPostAdminSummary>>();

function createPost(overrides: Partial<PostAdminSummary> = {}): PostAdminSummary {
  return {
    postId: "019ac0d6-d400-7000-8000-000000000301",
    authorId: "019ac0d6-d400-7000-8000-000000000201",
    authorNickname: "潮汐记录员",
    title: "海岸徒步路线",
    postType: "IMAGE",
    status: "PUBLISHED",
    visibility: "PUBLIC",
    createdAt: "2026-12-08T06:00:00Z",
    ...overrides,
  };
}

function createPage(items: PostAdminSummary[]): PageResultPostAdminSummary {
  return { items, page: 1, pageSize: 10, total: items.length, hasMore: false };
}

function createSessionUser(): AuthUserResp {
  return {
    userId: "019ac0d6-d400-7000-8000-000000000403",
    username: "admin",
    nickname: "后台管理员",
    email: "admin@example.com",
    bio: "",
    roles: ["ROLE_ADMIN"],
    permissions: ["admin:access", "admin:post:manage", "admin:comment:manage"],
    status: "NORMAL",
  };
}

async function renderPanel(initialPath = "/posts") {
  const pinia = createPinia();
  setActivePinia(pinia);
  const session = useAdminSessionStore(pinia);
  session.applySession("admin-token", createSessionUser());
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [{ path: "/posts", name: "admin-posts", component: PostsPanel }],
  });
  await router.push(initialPath);
  await router.isReady();
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const rendered = render(PostsPanel, {
    global: { plugins: [pinia, [VueQueryPlugin, { queryClient }], router] },
  });
  return { ...rendered, router };
}

describe("PostsPanel", () => {
  afterEach(cleanup);

  beforeEach(() => {
    listPostsMock.mockReset();
    listPostsMock.mockResolvedValue(createPage([createPost()]));
    useMockHandlers(
      getListPostsMockHandler(() => listPostsMock()),
      getTakedownPostMockHandler(() => Promise.resolve()),
      getRestorePostMockHandler(() => Promise.resolve()),
      getDeletePost1MockHandler(() => Promise.resolve()),
    );
  });

  it("切换作品状态或形态会丢弃未提交的关键词草稿，外部路由变化仍同步输入框", async () => {
    const { findByLabelText, findByRole, router } = await renderPanel("/posts?keyword=已生效");
    const keywordInput = (await findByLabelText("关键词")) as HTMLInputElement;
    expect(keywordInput.value).toBe("已生效");

    await fireEvent.update(keywordInput, "未提交关键词");
    expect(keywordInput.value).toBe("未提交关键词");
    await fireEvent.change(await findByRole("combobox", { name: "作品状态" }), {
      target: { value: "TAKEDOWN" },
    });

    await waitFor(() => expect(router.currentRoute.value.query.status).toBe("TAKEDOWN"));
    expect(keywordInput.value).toBe("已生效");

    await fireEvent.update(keywordInput, "另一份草稿");
    expect(keywordInput.value).toBe("另一份草稿");
    await fireEvent.change(await findByRole("combobox", { name: "作品形态" }), {
      target: { value: "VIDEO" },
    });

    await waitFor(() => expect(router.currentRoute.value.query.type).toBe("VIDEO"));
    expect(keywordInput.value).toBe("已生效");

    await router.push("/posts?keyword=外部路由");
    await waitFor(() => expect(keywordInput.value).toBe("外部路由"));
  });
});
