import { cleanup, render, screen, waitFor } from "@testing-library/vue";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { HlsModule, PlayableMedia } from "../models";
import VideoPlayer from "../VideoPlayer.vue";

const baseMedia: PlayableMedia = {
  assetId: "asset-1",
  mediaType: "VIDEO",
  rawUrl: "/videos/asset-1.mp4",
  coverUrl: null,
  hlsUrl: null,
  playMode: "RANGE",
};

beforeEach(() => {
  // happy-dom 默认不返回 HLS 支持，固定下来让分支可控
  HTMLMediaElement.prototype.canPlayType = () => "";
});

afterEach(() => {
  cleanup();
});

describe("VideoPlayer", () => {
  it("RANGE 模式通过公开流地址播放", () => {
    const { container } = render(VideoPlayer, { props: { media: baseMedia } });

    const video = container.querySelector("video");
    expect(video?.src).toContain("/api/v1/public/media/asset-1/raw");
    expect(
      container.querySelector("[data-testid='video-player']")?.getAttribute("data-play-mode"),
    ).toBe("RANGE");
  });

  it("HLS 模式在浏览器不支持原生播放时交给 hls.js", async () => {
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

    const { container } = render(VideoPlayer, {
      props: {
        media: { ...baseMedia, playMode: "HLS", hlsUrl: "https://cdn.test/index.m3u8" },
        hlsLoader: loader,
      },
    });

    await waitFor(() => expect(loader).toHaveBeenCalled());
    await waitFor(() => expect(loadSource).toHaveBeenCalledWith("https://cdn.test/index.m3u8"));
    expect(attachMedia).toHaveBeenCalled();
    // 交给 hls.js 后，原生 <video> 不应再去拉 m3u8
    expect(container.querySelector("video")?.getAttribute("src") ?? "").toBe("");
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

    expect(await screen.findByText(/无法播放/)).toBeTruthy();
  });

  it("浏览器原生支持 HLS 时直接使用 m3u8 地址", () => {
    HTMLMediaElement.prototype.canPlayType = () => "probably";

    const { container } = render(VideoPlayer, {
      props: {
        media: { ...baseMedia, playMode: "HLS", hlsUrl: "https://cdn.test/index.m3u8" },
      },
    });

    expect(container.querySelector("video")?.src).toContain("https://cdn.test/index.m3u8");
  });
});
