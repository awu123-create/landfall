import { describe, expect, it } from "vitest";
import type { UploadLimits } from "../models";
import { FALLBACK_LIMITS, formatBytes, validateFiles } from "../validation";

const limits: UploadLimits = {
  ...FALLBACK_LIMITS,
  maxImageBytes: 1024,
  maxVideoBytes: 4096,
  maxImagesPerPost: 9,
};

function image(name: string, size = 100): File {
  return new File([new Uint8Array(size)], name, { type: "image/jpeg" });
}

function video(name: string, size = 100): File {
  return new File([new Uint8Array(size)], name, { type: "video/mp4" });
}

const emptyContext = { imageCount: 0, hasVideo: false };

describe("validateFiles", () => {
  it("接受 1~9 张图片", () => {
    const picked = Array.from({ length: 9 }, (_, index) => image(`p${index}.jpg`));
    expect(validateFiles(picked, emptyContext, limits)).toBeNull();
  });

  it("超过 9 张图片时拒绝", () => {
    const picked = Array.from({ length: 10 }, (_, index) => image(`p${index}.jpg`));
    expect(validateFiles(picked, emptyContext, limits)).toContain("最多上传 9 张图片");
  });

  it("已有图片时继续追加超过上限也拒绝", () => {
    expect(
      validateFiles([image("x.jpg"), image("y.jpg")], { imageCount: 8, hasVideo: false }, limits),
    ).toContain("最多上传 9 张图片");
  });

  it("图片与视频混排时拒绝", () => {
    expect(validateFiles([image("a.jpg"), video("b.mp4")], emptyContext, limits)).toContain(
      "不能混排",
    );
  });

  it("已有视频时不能再选图片", () => {
    expect(validateFiles([image("a.jpg")], { imageCount: 0, hasVideo: true }, limits)).toContain(
      "不能继续添加图片",
    );
  });

  it("已有图片时不能再选视频", () => {
    expect(validateFiles([video("a.mp4")], { imageCount: 2, hasVideo: false }, limits)).toContain(
      "不能混排",
    );
  });

  it("单个视频重复选择时拒绝", () => {
    expect(validateFiles([video("a.mp4"), video("b.mp4")], emptyContext, limits)).toContain(
      "不能混排",
    );
  });

  it("超出单张图片大小上限时拒绝并带文件名", () => {
    expect(validateFiles([image("big.jpg", 2048)], emptyContext, limits)).toContain("big.jpg");
  });

  it("超出视频大小上限时拒绝", () => {
    expect(validateFiles([video("big.mp4", 8192)], emptyContext, limits)).toContain("big.mp4");
  });

  it("不支持的类型整批拒绝", () => {
    const gif = new File([new Uint8Array(10)], "a.gif", { type: "image/gif" });
    expect(validateFiles([gif], emptyContext, limits)).toContain("仅支持");
  });

  it("空选择直接放行，不误报", () => {
    expect(validateFiles([], emptyContext, limits)).toBeNull();
  });
});

describe("formatBytes", () => {
  it("按 MB / KB / B 渲染", () => {
    expect(formatBytes(50 * 1024 * 1024)).toBe("50MB");
    expect(formatBytes(2048)).toBe("2KB");
    expect(formatBytes(512)).toBe("512B");
  });
});
