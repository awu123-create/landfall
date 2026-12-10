import { cleanup, fireEvent, render } from "@testing-library/vue";
import { afterEach, beforeAll, describe, expect, it } from "vitest";
import { PostCard, WaterfallGrid } from "../index";
import type { PostCardItem } from "../models";

beforeAll(() => {
  // happy-dom 不提供 IntersectionObserver，测试里只需要让它不报错即可。
  if (typeof globalThis.IntersectionObserver === "undefined") {
    globalThis.IntersectionObserver = class {
      observe(): void {}
      unobserve(): void {}
      disconnect(): void {}
      takeRecords(): [] {
        return [];
      }
    } as unknown as typeof IntersectionObserver;
  }
});

afterEach(() => {
  cleanup();
});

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

  it("视频卡片在封面上叠加播放标记", () => {
    const { container } = render(PostCard, {
      props: { post: createPost({ contentType: "VIDEO", coverUrl: "https://example.test/v.jpg" }) },
    });

    expect(container.querySelector("img")).not.toBeNull();
    expect(container.querySelector(".fill-current")).not.toBeNull();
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
    const { getAllByRole, emitted } = render(PostCard, { props: { post: createPost() } });
    const mainButton = getAllByRole("button")[0];
    if (!mainButton) throw new Error("卡片没有渲染出主体按钮");

    await fireEvent.click(mainButton);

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

    await fireEvent.click(getByRole("button"));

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

  it("还有下一页时提示上滑加载", () => {
    const { getByText } = render(WaterfallGrid, {
      props: { posts: [createPost()], hasMore: true },
    });

    expect(getByText("上滑加载更多")).toBeTruthy();
  });

  it("点击卡片向上抛出作品 ID", async () => {
    const { getAllByRole, emitted } = render(WaterfallGrid, {
      props: { posts: [createPost({ postId: "p-9" })] },
    });

    await fireEvent.click(getAllByRole("button")[0]);

    expect(emitted().select?.[0]).toEqual(["p-9"]);
  });
});
