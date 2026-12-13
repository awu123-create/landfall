import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/vue";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { HlsModule, PlayableMedia } from "../models";
import VideoPlayer from "../VideoPlayer.vue";

const baseMedia: PlayableMedia = {
  assetId: "asset-1",
  mediaType: "VIDEO",
  rawUrl: "http://localhost:9000/landfall-media/media/asset-1/original.mp4?X-Amz-Signature=demo",
  coverUrl: null,
  hlsUrl: null,
  playMode: "RANGE",
};

beforeEach(() => {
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

  it("浏览器原生支持 HLS 时直接使用 m3u8 地址", () => {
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

  it("原生视频加载失败后可重新加载并向上抛出重载事件", async () => {
    const { getByLabelText, getByRole, queryByRole, emitted } = render(VideoPlayer, {
      props: { media: baseMedia },
    });
    const video = getByLabelText("视频播放器") as HTMLVideoElement;
    const loadMock = vi.fn();
    video.load = loadMock;

    await fireEvent.error(video);
    expect(getByRole("alert").textContent).toContain("视频加载失败");

    await fireEvent.click(getByRole("button", { name: "重新加载媒体" }));

    expect(queryByRole("alert")).toBeNull();
    expect(loadMock).toHaveBeenCalledTimes(1);
    expect(emitted().reload).toHaveLength(1);
  });
});
