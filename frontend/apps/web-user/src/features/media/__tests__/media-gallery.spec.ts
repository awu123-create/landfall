import { cleanup, fireEvent, render } from "@testing-library/vue";
import { afterEach, describe, expect, it, vi } from "vitest";
import MediaGallery from "../MediaGallery.vue";
import type { PlayableMedia } from "../models";

function image(assetId: string, rawUrl: string): PlayableMedia {
  return { assetId, rawUrl, mediaType: "IMAGE", playMode: "IMAGE", coverUrl: null };
}

function video(assetId: string, rawUrl: string): PlayableMedia {
  return { assetId, rawUrl, mediaType: "VIDEO", playMode: "RANGE", coverUrl: null };
}

afterEach(() => {
  cleanup();
});

describe("MediaGallery", () => {
  it("预签名 URL 更新但素材序列不变时保留当前图片，序列变化才回到第一张", async () => {
    const initialMedia = [
      image("a-1", "https://cdn.test/one-old.jpg"),
      image("a-2", "https://cdn.test/two-old.jpg"),
    ];
    const { getByRole, getByAltText, rerender } = render(MediaGallery, {
      props: { media: initialMedia, title: "海边日记" },
    });

    await fireEvent.click(getByRole("button", { name: "下一张" }));
    expect(getByAltText("海边日记 的第 2 张图").getAttribute("src")).toBe(
      "https://cdn.test/two-old.jpg",
    );

    await rerender({
      media: [
        image("a-1", "https://cdn.test/one-new.jpg"),
        image("a-2", "https://cdn.test/two-new.jpg"),
      ],
      title: "海边日记",
    });
    expect(getByAltText("海边日记 的第 2 张图").getAttribute("src")).toBe(
      "https://cdn.test/two-new.jpg",
    );

    await rerender({ media: [image("a-3", "https://cdn.test/three.jpg")], title: "海边日记" });
    expect(getByAltText("海边日记 的第 1 张图").getAttribute("src")).toBe(
      "https://cdn.test/three.jpg",
    );
  });

  it("裂图后显示显式失败态，点击重新加载只向上发起一次重载", async () => {
    const { getByAltText, getByRole, queryByRole, emitted } = render(MediaGallery, {
      props: { media: [image("a-1", "https://cdn.test/expired.jpg")], title: "海边日记" },
    });

    await fireEvent.error(getByAltText("海边日记 的第 1 张图"));
    expect(getByRole("alert").textContent).toContain("媒体加载失败");

    await fireEvent.click(getByRole("button", { name: "重新加载媒体" }));

    expect(emitted().reload).toHaveLength(1);
    expect(queryByRole("alert")).toBeNull();
  });

  it("视频加载失败后的重载按钮经 MediaGallery 向上透传", async () => {
    const { getByLabelText, getByRole, queryByRole, emitted } = render(MediaGallery, {
      props: { media: [video("v-1", "https://cdn.test/expired.mp4")], title: "海边视频" },
    });
    const player = getByLabelText("视频播放器") as HTMLVideoElement;
    player.load = vi.fn();

    await fireEvent.error(player);
    expect(getByRole("alert").textContent).toContain("视频加载失败");

    await fireEvent.click(getByRole("button", { name: "重新加载媒体" }));

    // 重载先向父组件索取新签名；新地址到达前保持「重新获取播放地址」状态，不拿过期旧链接重试
    expect(queryByRole("alert")?.textContent).toContain("正在重新获取播放地址");
    expect(emitted().reload).toHaveLength(1);
  });
});
