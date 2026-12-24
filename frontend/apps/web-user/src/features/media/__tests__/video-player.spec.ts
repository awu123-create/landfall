import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/vue";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { HlsModule, PlayableMedia } from "../models";
import VideoPlayer from "../VideoPlayer.vue";

type HlsErrorHandler = (event: string, data: { fatal?: boolean }) => void;

/** 触发 hls.js 替身登记的错误回调；未订阅说明组件漏了 instance.on，直接让用例失败。 */
function fireHlsError(handler: HlsErrorHandler | null, fatal: boolean): void {
  if (!handler) throw new Error("hls.js error handler 未订阅");
  handler("hlsError", { fatal });
}
const baseMedia: PlayableMedia = {
  assetId: "asset-1",
  mediaType: "VIDEO",
  rawUrl: "http://localhost:9000/landfall-media/media/asset-1/original.mp4?X-Amz-Signature=demo",
  coverUrl: null,
  hlsUrl: null,
  playMode: "RANGE",
};

beforeEach(() => {
  // 模拟 Chromium：有 MediaSource 时优先 hls.js（原生 canPlayType 不再作为依据）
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

  it("HLS 模式在浏览器不支持原生播放时交给 hls.js，并在流地址更新后重建", async () => {
    const attachMedia = vi.fn();
    const loadSource = vi.fn();
    const destroy = vi.fn();
    class FakeHls {
      static isSupported(): boolean {
        return true;
      }

      attachMedia = attachMedia;
      loadSource = loadSource;
      destroy = destroy;
    }
    const loader = vi.fn(async () => FakeHls as unknown as HlsModule);
    const initialMedia = {
      ...baseMedia,
      playMode: "HLS" as const,
      hlsUrl: "https://cdn.test/one.m3u8",
    };
    const { getByLabelText, rerender } = render(VideoPlayer, {
      props: { media: initialMedia, hlsLoader: loader },
    });

    await waitFor(() => expect(loadSource).toHaveBeenCalledWith("https://cdn.test/one.m3u8"));
    expect(attachMedia).toHaveBeenCalled();
    expect((getByLabelText("视频播放器") as HTMLVideoElement).getAttribute("src") ?? "").toBe("");

    await rerender({
      media: { ...initialMedia, hlsUrl: "https://cdn.test/two.m3u8" },
      hlsLoader: loader,
    });

    await waitFor(() => expect(loadSource).toHaveBeenCalledWith("https://cdn.test/two.m3u8"));
    expect(destroy).toHaveBeenCalled();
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
        media: { ...baseMedia, playMode: "HLS", hlsUrl: "https://cdn.test/index.m3u8" },
        hlsLoader: async () => UnsupportedHls as unknown as HlsModule,
      },
    });

    expect((await screen.findByRole("alert")).textContent).toContain("无法播放");
  });

  it("完全没有 MediaSource 的环境（旧版 iOS Safari）才交给原生播放", () => {
    Object.defineProperty(window, "MediaSource", {
      value: undefined,
      configurable: true,
      writable: true,
    });
    HTMLMediaElement.prototype.canPlayType = () => "probably";

    const { getByLabelText } = render(VideoPlayer, {
      props: {
        media: { ...baseMedia, playMode: "HLS", hlsUrl: "https://cdn.test/index.m3u8" },
      },
    });

    expect((getByLabelText("视频播放器") as HTMLVideoElement).src).toContain(
      "https://cdn.test/index.m3u8",
    );
  });

  it("原生视频加载失败后先向上抛出重载事件，等新签名地址到达再重挂", async () => {
    const { getByLabelText, getByRole, queryByRole, emitted, rerender } = render(VideoPlayer, {
      props: { media: baseMedia },
    });
    const video = getByLabelText("视频播放器") as HTMLVideoElement;

    await fireEvent.error(video);
    expect(getByRole("alert").textContent).toContain("视频加载失败");

    await fireEvent.click(getByRole("button", { name: "重新加载媒体" }));

    expect(emitted().reload).toHaveLength(1);
    expect(getByRole("alert").textContent).toContain("正在重新获取播放地址");

    const renewed = "https://cdn.test/original.mp4?X-Amz-Signature=renewed";
    await rerender({ media: { ...baseMedia, rawUrl: renewed } });
    await waitFor(() => expect(video.src).toBe(renewed));
    expect(queryByRole("alert")).toBeNull();
  });
});

describe("VideoPlayer · 持久 404 与异步卸载", () => {
  it("持久 404 时最多自动重签一次；手动重载先等新签名，不复用旧链接", async () => {
    const handlers: Array<(...args: unknown[]) => void> = [];
    const attachMedia = vi.fn();
    const loadSource = vi.fn();
    const destroy = vi.fn();
    class StormHls {
      static isSupported(): boolean {
        return true;
      }

      attachMedia = attachMedia;
      loadSource = loadSource;
      destroy = destroy;
      on(event: string, callback: (...args: unknown[]) => void): void {
        if (event === "hlsError") handlers.push(callback);
      }
    }
    const loader = vi.fn(async () => StormHls as unknown as HlsModule);
    const media = {
      ...baseMedia,
      playMode: "HLS" as const,
      hlsUrl: "https://cdn.test/index.m3u8?exp=1",
    };
    const { rerender, emitted, getByRole } = render(VideoPlayer, {
      props: { media, hlsLoader: loader },
    });
    const fireFatal = () => {
      const handler = handlers[handlers.length - 1];
      if (!handler) throw new Error("hls.js error handler 未订阅");
      handler("hlsError", { fatal: true });
    };

    await waitFor(() => expect(handlers).toHaveLength(1));
    fireFatal();
    expect(emitted().reload).toHaveLength(1);

    await rerender({
      media: { ...media, hlsUrl: "https://cdn.test/index.m3u8?exp=2" },
      hlsLoader: loader,
    });
    await waitFor(() => expect(handlers).toHaveLength(2));
    fireFatal();
    expect(emitted().reload).toHaveLength(1);
    expect(await screen.findByText("视频加载失败，请稍后重试")).toBeTruthy();
    expect(loadSource).toHaveBeenCalledTimes(2);

    await fireEvent.click(getByRole("button", { name: "重新加载媒体" }));
    expect(emitted().reload).toHaveLength(2);
    expect(loadSource).toHaveBeenCalledTimes(2);
    expect(screen.getByText(/正在重新获取播放地址/)).toBeTruthy();

    await rerender({
      media: { ...media, hlsUrl: "https://cdn.test/index.m3u8?exp=3" },
      hlsLoader: loader,
    });
    await waitFor(() =>
      expect(loadSource).toHaveBeenLastCalledWith("https://cdn.test/index.m3u8?exp=3"),
    );
    await waitFor(() => expect(handlers).toHaveLength(3));
    fireFatal();
    expect(emitted().reload).toHaveLength(2);
    expect(await screen.findByText("视频加载失败，请稍后重试")).toBeTruthy();
  });

  it("Safari 原生 HLS 分支首次过期自动重签一次，再次失败停在错误态", async () => {
    Object.defineProperty(window, "MediaSource", {
      value: undefined,
      configurable: true,
      writable: true,
    });
    const media = {
      ...baseMedia,
      playMode: "HLS" as const,
      hlsUrl: "https://cdn.test/index.m3u8?exp=1",
    };
    const { getByLabelText, emitted, rerender } = render(VideoPlayer, { props: { media } });
    const video = getByLabelText("视频播放器") as HTMLVideoElement;

    await fireEvent.error(video);
    expect(emitted().reload).toHaveLength(1);
    expect(screen.getByText(/正在重新获取播放地址/)).toBeTruthy();

    await rerender({ media: { ...media, hlsUrl: "https://cdn.test/index.m3u8?exp=2" } });
    await fireEvent.error(video);
    expect(emitted().reload).toHaveLength(1);
    expect(await screen.findByText("视频加载失败，请稍后重试")).toBeTruthy();
  });

  it("异步加载 hls.js 期间卸载不会创建吸附到旧实例的播放器", async () => {
    const deferred: { resolve?: (mod: HlsModule) => void } = {};
    const loader = vi.fn(
      () =>
        new Promise<HlsModule>((resolve) => {
          deferred.resolve = resolve;
        }),
    );
    const attachMedia = vi.fn();
    const loadSource = vi.fn();
    class LateHls {
      static isSupported(): boolean {
        return true;
      }

      attachMedia = attachMedia;
      loadSource = loadSource;
      destroy = vi.fn();
    }
    const { unmount } = render(VideoPlayer, {
      props: {
        media: { ...baseMedia, playMode: "HLS", hlsUrl: "https://cdn.test/index.m3u8" },
        hlsLoader: loader,
      },
    });

    unmount();
    deferred.resolve?.(LateHls as unknown as HlsModule);
    await Promise.resolve();
    await Promise.resolve();

    expect(attachMedia).not.toHaveBeenCalled();
    expect(loadSource).not.toHaveBeenCalled();
  });
});

describe("VideoPlayer · hls.js 错误处理", () => {
  it("致命错误首次自动请求重签，并展示恢复中的提示", async () => {
    let onHandler: ((event: string, data: { fatal?: boolean }) => void) | null = null;
    class FakeHls {
      static isSupported(): boolean {
        return true;
      }

      attachMedia = vi.fn();
      loadSource = vi.fn();
      destroy = vi.fn();
      on = (_event: string, callback: (event: string, data: { fatal?: boolean }) => void): void => {
        onHandler = callback;
      };
    }
    const loader = vi.fn(async () => FakeHls as unknown as HlsModule);

    const rendered = render(VideoPlayer, {
      props: {
        media: { ...baseMedia, playMode: "HLS", hlsUrl: "https://cdn.test/index.m3u8" },
        hlsLoader: loader,
      },
    });

    await waitFor(() => expect(onHandler).not.toBeNull());
    fireHlsError(onHandler, true);

    await waitFor(() => expect(rendered.emitted("reload")).toHaveLength(1));
    expect(await screen.findByText(/正在重新获取播放地址/)).toBeTruthy();
  });

  it("同一地址再次致命错误时不再自动重签，转为可手动重试", async () => {
    let onHandler: ((event: string, data: { fatal?: boolean }) => void) | null = null;
    class FakeHls {
      static isSupported(): boolean {
        return true;
      }

      attachMedia = vi.fn();
      loadSource = vi.fn();
      destroy = vi.fn();
      on = (_event: string, callback: (event: string, data: { fatal?: boolean }) => void): void => {
        onHandler = callback;
      };
    }
    const loader = vi.fn(async () => FakeHls as unknown as HlsModule);

    const rendered = render(VideoPlayer, {
      props: {
        media: { ...baseMedia, playMode: "HLS", hlsUrl: "https://cdn.test/index.m3u8" },
        hlsLoader: loader,
      },
    });

    await waitFor(() => expect(onHandler).not.toBeNull());
    fireHlsError(onHandler, true);
    fireHlsError(onHandler, true);

    await waitFor(() => expect(screen.getByText(/视频加载失败，请稍后重试/)).toBeTruthy());
    expect(rendered.emitted("reload")).toHaveLength(1);
    expect(screen.getByRole("button", { name: "重新加载媒体" })).toBeTruthy();
  });

  it("非致命错误不改变播放器状态", async () => {
    let onHandler: ((event: string, data: { fatal?: boolean }) => void) | null = null;
    class FakeHls {
      static isSupported(): boolean {
        return true;
      }

      attachMedia = vi.fn();
      loadSource = vi.fn();
      destroy = vi.fn();
      on = (_event: string, callback: (event: string, data: { fatal?: boolean }) => void): void => {
        onHandler = callback;
      };
    }
    const loader = vi.fn(async () => FakeHls as unknown as HlsModule);

    const rendered = render(VideoPlayer, {
      props: {
        media: { ...baseMedia, playMode: "HLS", hlsUrl: "https://cdn.test/index.m3u8" },
        hlsLoader: loader,
      },
    });

    await waitFor(() => expect(onHandler).not.toBeNull());
    fireHlsError(onHandler, false);

    expect(rendered.emitted("reload")).toBeUndefined();
    expect(screen.queryByRole("button", { name: "重新加载媒体" })).toBeNull();
  });
});

describe("VideoPlayer 签名重载后续播", () => {
  it("首次致命错误后重取签名，并在新地址 loadedmetadata 时回到原播放位置", async () => {
    const errors: Array<(...args: unknown[]) => void> = [];
    class ResumeHls {
      static isSupported(): boolean {
        return true;
      }

      attachMedia = vi.fn();
      loadSource = vi.fn();
      destroy = vi.fn();

      on(event: string, callback: (...args: unknown[]) => void): void {
        if (event === "hlsError") errors.push(callback);
      }
    }
    const loader = vi.fn(async () => ResumeHls as unknown as HlsModule);

    const { container, rerender, emitted } = render(VideoPlayer, {
      props: {
        media: {
          ...baseMedia,
          playMode: "HLS",
          hlsUrl: "/api/v1/public/media/a/index.m3u8?exp=1&sig=x",
        },
        hlsLoader: loader,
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

    await waitFor(() => expect(errors).toHaveLength(1));
    const notify = errors[0];
    expect(notify).toBeDefined();
    notify?.("hlsError", { fatal: true });
    expect(emitted().reload).toHaveLength(1);

    await rerender({
      media: {
        ...baseMedia,
        playMode: "HLS",
        hlsUrl: "/api/v1/public/media/a/index.m3u8?exp=2&sig=y",
      },
      hlsLoader: loader,
    });
    await waitFor(() => expect(loader).toHaveBeenCalledTimes(2));

    video.dispatchEvent(new Event("loadedmetadata"));
    expect(currentTime).toBe(42);
  });
});
