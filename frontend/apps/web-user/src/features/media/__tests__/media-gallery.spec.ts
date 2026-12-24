import { cleanup, fireEvent, render, waitFor } from "@testing-library/vue";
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

    await fireEvent.click(getByRole("button", { name: "查看第 1 张图" }));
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

  it("裂图后点击重新加载会调用父层回调并恢复图片", async () => {
    const requestReload = vi.fn(async () => true);
    const { getByAltText, getByRole, queryByRole } = render(MediaGallery, {
      props: {
        media: [image("a-1", "https://cdn.test/expired.jpg")],
        title: "海边日记",
        requestReload,
      },
    });

    await fireEvent.error(getByAltText("海边日记 的第 1 张图"));
    expect(getByRole("alert").textContent).toContain("媒体加载失败");

    await fireEvent.click(getByRole("button", { name: "重新加载媒体" }));

    await waitFor(() => expect(requestReload).toHaveBeenCalledTimes(1));
    expect(queryByRole("alert")).toBeNull();
  });

  it("视频重载按钮经 MediaGallery 透传同一个可等待回调", async () => {
    const requestReload = vi.fn<() => Promise<boolean>>().mockResolvedValue(false);
    const { getByLabelText, getByRole } = render(MediaGallery, {
      props: {
        media: [video("v-1", "https://cdn.test/expired.mp4")],
        title: "海边视频",
        requestReload,
      },
    });
    const player = getByLabelText("视频播放器") as HTMLVideoElement;
    player.load = vi.fn();

    await fireEvent.error(player);
    // RANGE 原生错误只提示，不自动重签（自动重签仅限 HLS 分支）。
    expect(requestReload).not.toHaveBeenCalled();
    expect(getByRole("alert").textContent).toContain("视频加载失败");

    await fireEvent.click(getByRole("button", { name: "重新加载媒体" }));

    // 手动重载必须先索取新签名；刷新失败时停在错误态，不重挂旧地址。
    await waitFor(() => expect(requestReload).toHaveBeenCalledTimes(1));
    expect(player.load).not.toHaveBeenCalled();
    expect(getByRole("alert").textContent).toContain("视频加载失败");
  });

  it("多图默认按宫格平铺：3 图左大右二、超过 4 张只铺前 4 张并提示剩余数", async () => {
    const three = [
      image("a-1", "https://cdn.test/1.jpg"),
      image("a-2", "https://cdn.test/2.jpg"),
      image("a-3", "https://cdn.test/3.jpg"),
    ];
    const { getByRole, queryByRole, rerender, queryByAltText } = render(MediaGallery, {
      props: { media: three, title: "多图" },
    });

    expect(queryByRole("button", { name: "下一张" })).toBeNull();
    getByRole("button", { name: "查看第 1 张图" });
    getByRole("button", { name: "查看第 3 张图" });
    expect(getByRole("button", { name: "查看第 1 张图" }).classList.contains("row-span-2")).toBe(
      true,
    );

    await rerender({
      media: [
        ...three,
        image("a-4", "https://cdn.test/4.jpg"),
        image("a-5", "https://cdn.test/5.jpg"),
      ],
      title: "多图",
    });
    expect(queryByAltText("多图 的第 5 张图")).toBeNull();
    expect(queryByAltText("多图 的第 4 张图")).toBeTruthy();
  });

  it("宫格点第 4 张进入单图浏览后仍能翻到最后一张", async () => {
    const five = [1, 2, 3, 4, 5].map((n) => image(`a-${n}`, `https://cdn.test/${n}.jpg`));
    const { getByRole, findByAltText, getByAltText } = render(MediaGallery, {
      props: { media: five, title: "五图" },
    });

    await fireEvent.click(getByRole("button", { name: "查看第 4 张图" }));
    await fireEvent.click(getByRole("button", { name: "下一张" }));
    expect(getByAltText("五图 的第 5 张图").getAttribute("src")).toBe("https://cdn.test/5.jpg");
    await findByAltText("五图 的第 5 张图");
  });
});
