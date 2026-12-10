import { fireEvent, render, waitFor } from "@testing-library/vue";
import { createPinia } from "pinia";
import { defineComponent, ref } from "vue";
import { beforeEach, describe, expect, it, vi } from "vitest";
import CollectionView from "../CollectionView.vue";

const pushMock = vi.fn();
vi.mock("vue-router", () => ({
  RouterLink: defineComponent({ name: "RouterLink", template: "<a><slot /></a>" }),
  useRouter: () => ({ push: pushMock }),
}));

vi.mock("@/layouts", () => ({
  AppShell: defineComponent({ name: "AppShell", template: "<div><slot /></div>" }),
}));

const { collectionsQueryMock } = vi.hoisted(() => ({ collectionsQueryMock: vi.fn() }));

vi.mock("@/features/interaction", () => ({
  useMyCollectionsQuery: (...args: unknown[]) => collectionsQueryMock(...args),
}));

function emptyState() {
  return {
    data: ref({
      items: [],
      page: 1,
      pageSize: 20,
      total: 0,
      hasMore: false,
    }),
    error: ref(null),
    isPending: ref(false),
  };
}

describe("collection view", () => {
  beforeEach(() => {
    pushMock.mockClear();
    vi.stubEnv("VITE_USE_MOCK_FEED", "false");
  });

  it("无收藏时给出空状态引导", async () => {
    collectionsQueryMock.mockReturnValue(emptyState());
    const { findByText } = render(CollectionView, { global: { plugins: [createPinia()] } });

    expect(await findByText(/还没有收藏作品/)).toBeTruthy();
  });

  it("渲染收藏列表并可跳转详情", async () => {
    collectionsQueryMock.mockReturnValue({
      data: ref({
        items: [
          {
            postId: "post-1",
            title: "在厦门住到了会呼吸的海景民宿",
            content: "推开门就是海",
            postType: "IMAGE",
            createdAt: "2026-12-09T10:00:00Z",
            likeCount: 12,
            collectCount: 3,
            commentCount: 1,
            collectedAt: "2026-12-09T12:00:00Z",
          },
        ],
        page: 1,
        pageSize: 20,
        total: 1,
        hasMore: false,
      }),
      error: ref(null),
      isPending: ref(false),
    });

    const { findByText, getByText } = render(CollectionView, {
      global: { plugins: [createPinia()] },
    });

    const title = await findByText("在厦门住到了会呼吸的海景民宿");
    expect(getByText(/共收藏 1 篇作品/)).toBeTruthy();

    await fireEvent.click(title);

    await waitFor(() =>
      expect(pushMock).toHaveBeenCalledWith({ name: "post-detail", params: { postId: "post-1" } }),
    );
  });
});
