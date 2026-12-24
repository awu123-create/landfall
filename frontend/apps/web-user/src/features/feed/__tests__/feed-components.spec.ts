import { cleanup, fireEvent, render, waitFor } from "@testing-library/vue";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { flattenPostPages, parseSearchCriteria, PostCard, WaterfallGrid } from "../index";
import type { PostCardItem } from "../models";

const observeMock = vi.fn();
const unobserveMock = vi.fn();
const disconnectMock = vi.fn();
const observerCallbacks: IntersectionObserverCallback[] = [];
const observerInstances: IntersectionObserver[] = [];

beforeEach(() => {
  observeMock.mockClear();
  unobserveMock.mockClear();
  disconnectMock.mockClear();
  observerCallbacks.length = 0;
  observerInstances.length = 0;
  globalThis.IntersectionObserver = class {
    constructor(callback: IntersectionObserverCallback) {
      observerCallbacks.push(callback);
      observerInstances.push(this as unknown as IntersectionObserver);
    }

    observe = observeMock;
    unobserve = unobserveMock;
    disconnect = disconnectMock;
    takeRecords(): [] {
      return [];
    }
  } as unknown as typeof IntersectionObserver;
});

afterEach(() => {
  cleanup();
});

function triggerIntersection(isIntersecting = true): void {
  const callback = observerCallbacks.at(-1);
  const instance = observerInstances.at(-1);
  if (!callback || !instance) throw new Error("哨兵尚未挂载观察器");
  callback([{ isIntersecting } as IntersectionObserverEntry], instance);
}

function createPost(overrides: Partial<PostCardItem> = {}): PostCardItem {
  return {
    postId: "p-1",
    title: "在厦门住到了会呼吸的海景民宿",
    coverUrl: "https://example.test/cover.jpg",
    contentType: "IMAGE",
    author: { userId: "u-1", nickname: "阿屿", avatarUrl: null },
    stats: { likeCount: 1284, collectCount: 12, commentCount: 3, ratingCount: 23, ratingAvg: 4.8 },
    createdAt: "2026-11-26T10:00:00+08:00",
    ...overrides,
  };
}

describe("PostCard", () => {
  it("图文卡片渲染封面与标题", () => {
    const { container, getByText } = render(PostCard, { props: { post: createPost() } });

    const image = container.querySelector("img");
    expect(image?.getAttribute("src")).toBe("https://example.test/cover.jpg");
    expect(image?.getAttribute("loading")).toBe("lazy");
    expect(getByText("在厦门住到了会呼吸的海景民宿")).toBeTruthy();
  });

  it("封面加载后按图片真实宽高比贴合卡片框，避免裁掉横图两侧", async () => {
    const { container } = render(PostCard, { props: { post: createPost() } });
    const image = container.querySelector("img");
    if (!image || !image.parentElement) throw new Error("cover frame missing");
    Object.defineProperty(image, "naturalWidth", { value: 800, configurable: true });
    Object.defineProperty(image, "naturalHeight", { value: 600, configurable: true });

    await fireEvent.load(image);

    const parts = image.parentElement.style.aspectRatio
      .split("/")
      .map((part) => Number(part.trim()));
    expect(parts.length).toBe(2);
    expect(parts[0] / parts[1]).toBeCloseTo(4 / 3, 2);
  });

  it("视频卡片通过可访问名称标识视频作品", () => {
    const { getByRole } = render(PostCard, {
      props: { post: createPost({ contentType: "VIDEO", coverUrl: "https://example.test/v.jpg" }) },
    });

    expect(
      getByRole("button", { name: "查看视频作品：在厦门住到了会呼吸的海景民宿" }),
    ).toBeTruthy();
  });

  it("视频缺少封面时渲染占位兜底而不是裂图", () => {
    const { container, getByText } = render(PostCard, {
      props: { post: createPost({ contentType: "VIDEO", coverUrl: null }) },
    });

    expect(container.querySelector("img")).toBeNull();
    expect(getByText("封面生成中")).toBeTruthy();
  });

  it("纯文本卡片不渲染封面，改为展示正文摘要", () => {
    const { container, getByText } = render(PostCard, {
      props: {
        post: createPost({
          contentType: "TEXT",
          coverUrl: null,
          excerpt: "它翻身的时候我以为它要醒了，结果只是换了个姿势继续睡。",
        }),
      },
    });

    expect(container.querySelector("img")).toBeNull();
    expect(getByText("它翻身的时候我以为它要醒了，结果只是换了个姿势继续睡。")).toBeTruthy();
  });

  it("点赞数过万时以「万」为单位展示", () => {
    const { getByText } = render(PostCard, {
      props: {
        post: createPost({
          stats: {
            likeCount: 12800,
            collectCount: 0,
            commentCount: 0,
            ratingCount: 0,
            ratingAvg: 0,
          },
        }),
      },
    });

    expect(getByText("1.3万")).toBeTruthy();
  });

  it("点击卡片主体抛出作品 ID", async () => {
    const { getByRole, emitted } = render(PostCard, { props: { post: createPost() } });

    await fireEvent.click(getByRole("button", { name: "查看作品：在厦门住到了会呼吸的海景民宿" }));

    expect(emitted().select?.[0]).toEqual(["p-1"]);
  });

  it("点击作者头像抛出作者 ID，且不触发打开作品", async () => {
    const { getByRole, emitted } = render(PostCard, { props: { post: createPost() } });

    await fireEvent.click(getByRole("button", { name: "查看 阿屿 的主页" }));

    expect(emitted().author?.[0]).toEqual(["u-1"]);
    expect(emitted().select).toBeUndefined();
  });
});

describe("WaterfallGrid", () => {
  it("首屏加载中展示骨架屏而不是空态", () => {
    const { getByTestId, queryByTestId } = render(WaterfallGrid, {
      props: { posts: [], isLoading: true },
    });

    expect(getByTestId("feed-skeleton")).toBeTruthy();
    expect(queryByTestId("feed-empty")).toBeNull();
  });

  it("加载失败展示错误态，点击重试抛出事件", async () => {
    const { getByRole, emitted } = render(WaterfallGrid, {
      props: { posts: [], isError: true },
    });

    await fireEvent.click(getByRole("button", { name: "重新加载" }));

    expect(emitted().retry).toBeTruthy();
  });

  it("没有作品时展示空态文案", () => {
    const { getByTestId, getByText } = render(WaterfallGrid, {
      props: { posts: [], emptyTitle: "还没有作品" },
    });

    expect(getByTestId("feed-empty")).toBeTruthy();
    expect(getByText("还没有作品")).toBeTruthy();
  });

  it("有数据时渲染卡片网格，并提示没有更多", () => {
    const { getByTestId, getAllByTestId, getByText } = render(WaterfallGrid, {
      props: { posts: [createPost(), createPost({ postId: "p-2", title: "第二篇" })] },
    });

    expect(getByTestId("feed-grid")).toBeTruthy();
    expect(getAllByTestId("post-card")).toHaveLength(2);
    expect(getByText("没有更多了")).toBeTruthy();
  });

  it("哨兵在首屏加载结束后挂载，相交时触发加载更多", async () => {
    const { rerender, emitted } = render(WaterfallGrid, {
      props: { posts: [], isLoading: true, hasMore: true },
    });
    expect(observeMock).not.toHaveBeenCalled();

    await rerender({ posts: [createPost()], isLoading: false, hasMore: true });
    await waitFor(() => expect(observeMock).toHaveBeenCalled());
    triggerIntersection();

    expect(emitted().loadMore).toHaveLength(1);
  });

  it("翻页结束未收到新的相交回调时不同步连拉，只重新订阅视口检测", async () => {
    const { rerender, emitted } = render(WaterfallGrid, {
      props: { posts: [createPost()], hasMore: true, isFetchingMore: false },
    });
    await waitFor(() => expect(observeMock).toHaveBeenCalled());
    triggerIntersection();
    expect(emitted().loadMore).toHaveLength(1);

    await rerender({ posts: [createPost()], hasMore: true, isFetchingMore: true });
    await rerender({ posts: [createPost()], hasMore: true, isFetchingMore: false });

    expect(emitted().loadMore).toHaveLength(1);
    triggerIntersection(false);
    expect(emitted().loadMore).toHaveLength(1);
  });

  it("大屏未铺满时重新订阅后收到相交回调才继续下一页", async () => {
    const { rerender, emitted } = render(WaterfallGrid, {
      props: { posts: [createPost()], hasMore: true, isFetchingMore: false },
    });
    await waitFor(() => expect(observeMock).toHaveBeenCalled());
    triggerIntersection();
    expect(emitted().loadMore).toHaveLength(1);

    await rerender({ posts: [createPost()], hasMore: true, isFetchingMore: true });
    triggerIntersection();
    expect(emitted().loadMore).toHaveLength(1);
    await rerender({ posts: [createPost()], hasMore: true, isFetchingMore: false });
    await waitFor(() => expect(unobserveMock).toHaveBeenCalled());
    expect(emitted().loadMore).toHaveLength(1);

    triggerIntersection();

    expect(emitted().loadMore).toHaveLength(2);
  });

  it("下一页失败保留列表并提供重试按钮", async () => {
    const { getByRole, emitted } = render(WaterfallGrid, {
      props: { posts: [createPost()], hasMore: true, isLoadMoreError: true },
    });
    await waitFor(() => expect(observeMock).toHaveBeenCalled());
    triggerIntersection();
    expect(emitted().loadMore).toBeUndefined();

    await fireEvent.click(getByRole("button", { name: "重试加载更多" }));

    expect(getByRole("alert").textContent).toContain("加载更多失败");
    expect(emitted().loadMore).toHaveLength(1);
  });

  it("还有下一页时提供可聚焦的加载更多按钮", async () => {
    const { getByRole, emitted } = render(WaterfallGrid, {
      props: { posts: [createPost()], hasMore: true },
    });

    await fireEvent.click(getByRole("button", { name: "加载更多" }));

    expect(emitted().loadMore).toHaveLength(1);
  });

  it("点击卡片向上抛出作品 ID", async () => {
    const { getByRole, emitted } = render(WaterfallGrid, {
      props: { posts: [createPost({ postId: "p-9" })] },
    });

    await fireEvent.click(getByRole("button", { name: "查看作品：在厦门住到了会呼吸的海景民宿" }));

    expect(emitted().select?.[0]).toEqual(["p-9"]);
  });
});

describe("feed pagination and search parsing", () => {
  it("跨页作品按 postId 保序去重", () => {
    const first = createPost();
    const second = createPost({ postId: "p-2", title: "第二篇" });

    expect(flattenPostPages([{ items: [first] }, { items: [first, second] }])).toEqual([
      first,
      second,
    ]);
  });

  it("归一化 URL 检索条件并识别日期倒挂", () => {
    const parsed = parseSearchCriteria({
      keyword: "  海景  ",
      type: "UNKNOWN",
      sort: "INVALID",
      from: "2026-12-03",
      to: "2026-12-01",
    });

    expect(parsed.criteria).toEqual({
      keyword: "海景",
      contentType: undefined,
      sort: "LATEST",
      from: "2026-12-03",
      to: "2026-12-01",
    });
    expect(parsed.hasDateRangeError).toBe(true);
    expect(parseSearchCriteria({ from: "2026-02-30" }).criteria.from).toBeUndefined();
  });
});
