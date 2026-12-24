import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/vue";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { HlsErrorData, HlsModule, PlayableMedia } from "../models";
import VideoPlayer from "../VideoPlayer.vue";

type HlsErrorHandler = (event: string, data: HlsErrorData) => void;

function deferred<T>() {
  let resolve!: (value: T) => void;
  let reject!: (reason?: unknown) => void;
  const promise = new Promise<T>((resolvePromise, rejectPromise) => {
    resolve = resolvePromise;
    reject = rejectPromise;
  });
  return { promise, resolve, reject };
}

async function flushAsync(): Promise<void> {
  await Promise.resolve();
  await Promise.resolve();
}

const baseMedia: PlayableMedia = {
  assetId: "asset-1",
  mediaType: "VIDEO",
  rawUrl: "http://localhost:9000/landfall-media/media/asset-1/original.mp4?X-Amz-Signature=demo",
  coverUrl: null,
  hlsUrl: null,
  playMode: "RANGE",
};

function hlsMedia(url: string, assetId = "asset-1"): PlayableMedia {
  return {
    ...baseMedia,
    assetId,
    playMode: "HLS",
    hlsUrl: url,
  };
}

function createHlsHarness() {
  const instances: FakeHls[] = [];
  class FakeHls {
    static isSupported(): boolean {
      return true;
    }

    attachMedia = vi.fn();
    loadSource = vi.fn();
    destroy = vi.fn();
    private errorHandler: HlsErrorHandler | null = null;

    constructor() {
      instances.push(this);
    }

    on(_event: string, callback: HlsErrorHandler): void {
      this.errorHandler = callback;
    }

    emitError(data: HlsErrorData): void {
      if (!this.errorHandler) throw new Error("hls.js error handler 未订阅");
      this.errorHandler("hlsError", data);
    }
  }

  return {
    instances,
    Hls: FakeHls as unknown as HlsModule,
    loader: vi.fn(async () => FakeHls as unknown as HlsModule),
  };
}

beforeEach(() => {
  // 模拟 Chromium：有 MediaSource 时优先 hls.js。
  Object.defineProperty(window, "MediaSource", {
    value: class {},
    configurable: true,
    writable: true,
  });
  HTMLMediaElement.prototype.canPlayType = () => "";
});

afterEach(() => {
  cleanup();
});

describe("VideoPlayer", () => {
  it("RANGE 模式直接使用预签名原视频地址播放，地址更新后同步更换 src", async () => {
    const { getByLabelText, rerender } = render(VideoPlayer, { props: { media: baseMedia } });
    const video = getByLabelText("视频播放器") as HTMLVideoElement;
    expect(video.src).toBe(baseMedia.rawUrl);

    const nextUrl = "https://cdn.test/original.mp4?X-Amz-Signature=renewed";
    await rerender({ media: { ...baseMedia, rawUrl: nextUrl } });

    await waitFor(() => expect(video.src).toBe(nextUrl));
    expect(screen.queryByRole("alert")).toBeNull();
  });

  it("HLS 模式交给 hls.js，并在流地址更新后销毁旧实例再重建", async () => {
    const { instances, loader } = createHlsHarness();
    const initialMedia = hlsMedia("https://cdn.test/one.m3u8");
    const { getByLabelText, rerender } = render(VideoPlayer, {
      props: { media: initialMedia, hlsLoader: loader },
    });

    await waitFor(() => expect(instances).toHaveLength(1));
    expect(instances[0]?.loadSource).toHaveBeenCalledWith("https://cdn.test/one.m3u8");
    expect(instances[0]?.attachMedia).toHaveBeenCalled();
    expect((getByLabelText("视频播放器") as HTMLVideoElement).getAttribute("src") ?? "").toBe("");

    await rerender({ media: hlsMedia("https://cdn.test/two.m3u8"), hlsLoader: loader });

    await waitFor(() => expect(instances).toHaveLength(2));
    expect(instances[0]?.destroy).toHaveBeenCalledTimes(1);
    expect(instances[1]?.loadSource).toHaveBeenCalledWith("https://cdn.test/two.m3u8");
  });

  it("视频封面直接使用预签名 poster 地址", () => {
    const coverUrl =
      "http://localhost:9000/landfall-media/media/asset-1/cover.jpg?X-Amz-Signature=cover";
    const { getByLabelText } = render(VideoPlayer, {
      props: { media: { ...baseMedia, coverUrl } },
    });

    expect(getByLabelText("视频播放器").getAttribute("poster")).toBe(coverUrl);
  });

  it("hls.js 不可用时降级为提示文案", async () => {
    class UnsupportedHls {
      static isSupported(): boolean {
        return false;
      }

      attachMedia = vi.fn();
      loadSource = vi.fn();
      destroy = vi.fn();
    }

    render(VideoPlayer, {
      props: {
        media: hlsMedia("https://cdn.test/index.m3u8"),
        hlsLoader: async () => UnsupportedHls as unknown as HlsModule,
      },
    });

    expect((await screen.findByRole("alert")).textContent).toContain("无法播放");
  });

  it("完全没有 MediaSource 的环境交给 Safari 原生 HLS 播放", () => {
    Object.defineProperty(window, "MediaSource", {
      value: undefined,
      configurable: true,
      writable: true,
    });
    HTMLMediaElement.prototype.canPlayType = () => "probably";

    const { getByLabelText } = render(VideoPlayer, {
      props: { media: hlsMedia("https://cdn.test/index.m3u8") },
    });

    expect((getByLabelText("视频播放器") as HTMLVideoElement).src).toContain(
      "https://cdn.test/index.m3u8",
    );
  });

  it("非致命 hls.js 错误不改变播放器状态", async () => {
    const { instances, loader } = createHlsHarness();
    const requestReload = vi.fn(async () => true);
    render(VideoPlayer, {
      props: {
        media: hlsMedia("https://cdn.test/index.m3u8"),
        hlsLoader: loader,
        requestReload,
      },
    });

    await waitFor(() => expect(instances).toHaveLength(1));
    instances[0]?.emitError({ fatal: false });

    expect(requestReload).not.toHaveBeenCalled();
    expect(screen.queryByRole("button", { name: "重新加载媒体" })).toBeNull();
  });
});

describe("VideoPlayer 状态恢复", () => {
  it("持续 404 换签新地址后仍失败时，同一素材只自动重签一次", async () => {
    const { instances, loader } = createHlsHarness();
    const requestReload = vi.fn<() => Promise<boolean>>();
    const rendered = render(VideoPlayer, {
      props: {
        media: hlsMedia("https://cdn.test/expired-1.m3u8"),
        hlsLoader: loader,
        requestReload,
      },
    });
    requestReload.mockImplementation(async () => {
      await rendered.rerender({
        media: hlsMedia("https://cdn.test/expired-2.m3u8"),
        hlsLoader: loader,
        requestReload,
      });
      return true;
    });

    await waitFor(() => expect(instances).toHaveLength(1));
    instances[0]?.emitError({ fatal: true, type: "network", details: "404" });

    await waitFor(() => expect(instances).toHaveLength(2));
    expect(requestReload).toHaveBeenCalledTimes(1);
    expect(instances[0]?.destroy).toHaveBeenCalledTimes(1);
    expect(instances[1]?.loadSource).toHaveBeenCalledWith("https://cdn.test/expired-2.m3u8");

    instances[0]?.emitError({ fatal: true });
    instances[1]?.emitError({ fatal: true, type: "network", details: "404" });

    expect(await screen.findByText("视频加载失败，请稍后重试")).toBeTruthy();
    expect(requestReload).toHaveBeenCalledTimes(1);
    expect(instances).toHaveLength(2);
    expect(screen.getByRole("button", { name: "重新加载媒体" })).toBeTruthy();
  });

  it("手动重载严格等待父层刷新，刷新成功但 URL 相同时才重挂并保留续播位置", async () => {
    const { instances, loader } = createHlsHarness();
    const requestReload = vi.fn<() => Promise<boolean>>().mockResolvedValueOnce(false);
    const { container, getByRole } = render(VideoPlayer, {
      props: {
        media: hlsMedia("https://cdn.test/same.m3u8"),
        hlsLoader: loader,
        requestReload,
      },
    });
    const video = container.querySelector("video") as HTMLVideoElement;
    let currentTime = 42;
    Object.defineProperty(video, "currentTime", {
      configurable: true,
      get: () => currentTime,
      set: (value: number) => {
        currentTime = value;
      },
    });

    await waitFor(() => expect(instances).toHaveLength(1));
    instances[0]?.emitError({ fatal: true });
    expect(await screen.findByText("视频加载失败，请稍后重试")).toBeTruthy();
    expect(instances).toHaveLength(1);
    expect(loader).toHaveBeenCalledTimes(1);

    const parentRefresh = deferred<boolean>();
    requestReload.mockImplementationOnce(() => parentRefresh.promise);
    await fireEvent.click(getByRole("button", { name: "重新加载媒体" }));
    await waitFor(() => expect(requestReload).toHaveBeenCalledTimes(2));
    expect(loader).toHaveBeenCalledTimes(1);
    expect(instances).toHaveLength(1);

    parentRefresh.resolve(true);
    await waitFor(() => expect(instances).toHaveLength(2));
    expect(instances[1]?.loadSource).toHaveBeenCalledWith("https://cdn.test/same.m3u8");

    currentTime = 0;
    await fireEvent(video, new Event("loadedmetadata"));
    expect(currentTime).toBe(42);
  });

  it("loader 乱序返回时只挂载最新世代", async () => {
    const firstLoader = deferred<HlsModule>();
    const secondLoader = deferred<HlsModule>();
    const { instances, Hls } = createHlsHarness();
    const loader = vi
      .fn<() => Promise<HlsModule>>()
      .mockImplementationOnce(() => firstLoader.promise)
      .mockImplementationOnce(() => secondLoader.promise);
    const { rerender } = render(VideoPlayer, {
      props: { media: hlsMedia("https://cdn.test/one.m3u8"), hlsLoader: loader },
    });

    await waitFor(() => expect(loader).toHaveBeenCalledTimes(1));
    await rerender({ media: hlsMedia("https://cdn.test/two.m3u8"), hlsLoader: loader });
    await waitFor(() => expect(loader).toHaveBeenCalledTimes(2));

    firstLoader.resolve(Hls);
    await flushAsync();
    expect(instances).toHaveLength(0);

    secondLoader.resolve(Hls);
    await waitFor(() => expect(instances).toHaveLength(1));
    expect(instances[0]?.loadSource).toHaveBeenCalledWith("https://cdn.test/two.m3u8");
  });

  it("loader 等待期间卸载后不再创建实例", async () => {
    const pendingLoader = deferred<HlsModule>();
    const { instances, Hls } = createHlsHarness();
    const loader = vi.fn(() => pendingLoader.promise);
    const { unmount } = render(VideoPlayer, {
      props: { media: hlsMedia("https://cdn.test/one.m3u8"), hlsLoader: loader },
    });

    await waitFor(() => expect(loader).toHaveBeenCalledTimes(1));
    unmount();
    pendingLoader.resolve(Hls);
    await flushAsync();

    expect(instances).toHaveLength(0);
  });

  it("Safari 原生 HLS 首次 error 自动换签并续播，第二次失败停止自动恢复", async () => {
    Object.defineProperty(window, "MediaSource", {
      value: undefined,
      configurable: true,
      writable: true,
    });
    const requestReload = vi.fn<() => Promise<boolean>>();
    const rendered = render(VideoPlayer, {
      props: {
        media: hlsMedia("https://cdn.test/native-1.m3u8"),
        requestReload,
      },
    });
    requestReload.mockImplementation(async () => {
      await rendered.rerender({
        media: hlsMedia("https://cdn.test/native-2.m3u8"),
        requestReload,
      });
      return true;
    });
    const video = rendered.getByLabelText("视频播放器") as HTMLVideoElement;
    video.load = vi.fn();
    let currentTime = 36;
    Object.defineProperty(video, "currentTime", {
      configurable: true,
      get: () => currentTime,
      set: (value: number) => {
        currentTime = value;
      },
    });

    await fireEvent.error(video);
    await waitFor(() => expect(video.src).toContain("native-2.m3u8"));
    expect(requestReload).toHaveBeenCalledTimes(1);
    expect(video.load).not.toHaveBeenCalled();

    currentTime = 0;
    await fireEvent(video, new Event("loadedmetadata"));
    expect(currentTime).toBe(36);

    await fireEvent.error(video);
    expect(await screen.findByText("视频加载失败，请稍后重试")).toBeTruthy();
    expect(requestReload).toHaveBeenCalledTimes(1);
    expect(video.load).not.toHaveBeenCalled();
  });

  it("刷新成功但新地址立刻失败时保留错误态与重载按钮", async () => {
    const { instances, Hls } = createHlsHarness();
    class UnsupportedHls {
      static isSupported(): boolean {
        return false;
      }

      attachMedia = vi.fn();
      loadSource = vi.fn();
      destroy = vi.fn();
    }
    const loader = vi
      .fn<() => Promise<HlsModule>>()
      .mockResolvedValueOnce(Hls)
      .mockResolvedValue(UnsupportedHls as unknown as HlsModule);
    const requestReload = vi.fn<() => Promise<boolean>>();
    const rendered = render(VideoPlayer, {
      props: {
        media: hlsMedia("https://cdn.test/expired-1.m3u8"),
        hlsLoader: loader,
        requestReload,
      },
    });
    requestReload.mockImplementation(async () => {
      await rendered.rerender({
        media: hlsMedia("https://cdn.test/expired-2.m3u8"),
        hlsLoader: loader,
        requestReload,
      });
      return true;
    });

    await waitFor(() => expect(instances).toHaveLength(1));
    instances[0]?.emitError({ fatal: true, type: "network", details: "404" });

    // 等所有微任务落地后看最终态：watcher 重挂写下的错误不能被 recoverMedia 的 URL 变化分支抹掉。
    await waitFor(() => expect(requestReload).toHaveBeenCalledTimes(1));
    await flushAsync();
    await flushAsync();
    await flushAsync();
    expect(screen.getByRole("alert").textContent).toContain("无法播放");
    expect(screen.getByRole("button", { name: "重新加载媒体" })).toBeTruthy();
  });

  it("hlsUrl 未变而 rawUrl 变化时只重挂一次", async () => {
    const { instances, loader } = createHlsHarness();
    const requestReload = vi.fn<() => Promise<boolean>>();
    const initial = hlsMedia("https://cdn.test/same.m3u8");
    const rendered = render(VideoPlayer, {
      props: { media: initial, hlsLoader: loader, requestReload },
    });
    requestReload.mockImplementation(async () => {
      await rendered.rerender({
        media: { ...initial, rawUrl: `${initial.rawUrl}?X-Amz-Signature=renewed` },
        hlsLoader: loader,
        requestReload,
      });
      return true;
    });

    await waitFor(() => expect(instances).toHaveLength(1));
    instances[0]?.emitError({ fatal: true, type: "network", details: "404" });

    await waitFor(() => expect(instances).toHaveLength(2));
    await flushAsync();
    await flushAsync();
    expect(instances).toHaveLength(2);
    expect(loader).toHaveBeenCalledTimes(2);
    expect(instances[1]?.loadSource).toHaveBeenCalledWith("https://cdn.test/same.m3u8");
  });
});
