import type {
  CompleteMediaUploadReq,
  CreateMediaUploadReq,
  CreateMediaUploadResp,
  MediaUploadResp,
  PresignedUploadTargetResp,
} from "@landfall/shared";
import {
  getCompleteMediaUploadMockHandler,
  getCreateMediaUploadMockHandler,
  useMockHandlers,
} from "@landfall/shared/mocks";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { createPinia } from "pinia";
import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/vue";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { UploadedMedia, UploadLimits } from "../models";
import { FALLBACK_LIMITS } from "../validation";

vi.mock("../direct-upload", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../direct-upload")>();
  return { ...actual, computeSha256Hex: vi.fn(), putPresignedObject: vi.fn() };
});

vi.mock("../derived-media", () => ({ deriveMedia: vi.fn() }));

// 只替换探测函数：时长判定与格式化仍走真实实现
vi.mock("../video-duration", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../video-duration")>();
  return { ...actual, probeVideoDuration: vi.fn() };
});

import MediaUploader from "../MediaUploader.vue";
import { deriveMedia } from "../derived-media";
import { computeSha256Hex, putPresignedObject } from "../direct-upload";
import { probeVideoDuration } from "../video-duration";

const createMediaUploadMock =
  vi.fn<(req: CreateMediaUploadReq) => Promise<CreateMediaUploadResp>>();
const completeMediaUploadMock =
  vi.fn<(sessionId: string, req: CompleteMediaUploadReq) => Promise<MediaUploadResp>>();
const deriveMediaMock = vi.mocked(deriveMedia);
const computeSha256HexMock = vi.mocked(computeSha256Hex);
const putPresignedObjectMock = vi.mocked(putPresignedObject);
const probeVideoDurationMock = vi.mocked(probeVideoDuration);

const limits: UploadLimits = {
  ...FALLBACK_LIMITS,
  maxVideoDurationSeconds: 60,
  maxVideoBytes: 10 * 1024 * 1024,
  maxImageBytes: 10 * 1024 * 1024,
};

function uploadTarget(sessionId: string): PresignedUploadTargetResp {
  return {
    method: "PUT",
    url: `https://object-storage.test/${sessionId}/original?X-Amz-Signature=signed`,
    expiresAt: "2026-01-01T00:00:00Z",
    headers: { "Content-Type": "image/png" },
  };
}

function uploadAuthorization(sessionId: string): CreateMediaUploadResp {
  return { sessionId, mediaType: "IMAGE", originalUpload: uploadTarget(sessionId) };
}

function uploadResponse(sessionId: string): MediaUploadResp {
  const assetId = sessionId.startsWith("session-")
    ? `asset-${sessionId.slice("session-".length)}`
    : sessionId;
  return {
    assetId,
    mediaType: "IMAGE",
    playMode: "IMAGE",
    rawUrl: `https://object-storage.test/${assetId}/original.png?X-Amz-Signature=read`,
    thumbUrl: `https://object-storage.test/${assetId}/thumb.jpg?X-Amz-Signature=read`,
    coverUrl: undefined,
    sizeBytes: 3,
    width: 100,
    height: 100,
  };
}

function renderUploader(modelValue: UploadedMedia[] = []) {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false }, mutations: { retry: false } },
  });
  return render(MediaUploader, {
    props: { modelValue, limits },
    global: { plugins: [createPinia(), [VueQueryPlugin, { queryClient }]] },
  });
}

function pickFiles(container: Element, files: File[]): Promise<unknown> {
  const input = container.querySelector('input[type="file"]');
  if (!(input instanceof HTMLInputElement)) {
    throw new Error("file input not found");
  }
  Object.defineProperty(input, "files", { value: files, configurable: true });
  return fireEvent.change(input);
}

beforeEach(() => {
  vi.clearAllMocks();
  probeVideoDurationMock.mockResolvedValue(120);
  deriveMediaMock.mockResolvedValue({
    width: null,
    height: null,
    durationSeconds: null,
    derivedBlob: null,
  });
  computeSha256HexMock.mockResolvedValue("a".repeat(64));
  createMediaUploadMock.mockImplementation(async (req) =>
    uploadAuthorization(`session-${req.fileName}`),
  );
  putPresignedObjectMock.mockResolvedValue(undefined);
  completeMediaUploadMock.mockImplementation(async (sessionId) => uploadResponse(sessionId));
  useMockHandlers(
    getCreateMediaUploadMockHandler(async ({ request }) =>
      createMediaUploadMock(await request.json()),
    ),
    getCompleteMediaUploadMockHandler(async ({ params, request }) =>
      completeMediaUploadMock(params.sessionId, await request.json()),
    ),
  );
});

afterEach(() => {
  cleanup();
});

describe("MediaUploader", () => {
  it("视频超过时长上限时拦截并提示，不进入上传流程", async () => {
    const { container } = renderUploader();
    const file = new File([new Uint8Array(8)], "long.mp4", { type: "video/mp4" });

    await pickFiles(container, [file]);

    await waitFor(() => {
      expect(screen.getByRole("alert").textContent).toContain("超过 60 秒上限");
    });
    expect(createMediaUploadMock).not.toHaveBeenCalled();
  });

  it("不支持的格式在选择阶段就被拒绝", async () => {
    const { container } = renderUploader();
    const file = new File([new Uint8Array(8)], "anim.gif", { type: "image/gif" });

    await pickFiles(container, [file]);

    await waitFor(() => {
      expect(screen.getByRole("alert").textContent).toContain("仅支持");
    });
    expect(createMediaUploadMock).not.toHaveBeenCalled();
  });

  it("三张图并发直传且逆序完成时仍按选图顺序写入", async () => {
    const pendingUploads = new Map<string, () => void>();
    putPresignedObjectMock.mockImplementation(
      async (_target, body) =>
        new Promise<void>((resolve) => {
          pendingUploads.set((body as File).name, () => resolve());
        }),
    );
    const result = renderUploader();
    const first = new File(["a"], "a.png", { type: "image/png" });
    const second = new File(["b"], "b.png", { type: "image/png" });
    const third = new File(["c"], "c.png", { type: "image/png" });

    await pickFiles(result.container, [first, second, third]);
    await waitFor(() => expect(pendingUploads.size).toBe(3));

    pendingUploads.get("c.png")?.();
    await waitFor(() =>
      expect(completeMediaUploadMock).toHaveBeenCalledWith("session-c.png", expect.anything()),
    );
    pendingUploads.get("b.png")?.();
    await waitFor(() =>
      expect(completeMediaUploadMock).toHaveBeenCalledWith("session-b.png", expect.anything()),
    );
    pendingUploads.get("a.png")?.();

    await waitFor(() => {
      const updates = result.emitted("update:modelValue");
      const latestEvent = updates?.at(-1) as [UploadedMedia[]] | undefined;
      expect(latestEvent?.[0].map((asset) => asset.assetId)).toEqual([
        "asset-a.png",
        "asset-b.png",
        "asset-c.png",
      ]);
    });
    expect(createMediaUploadMock).toHaveBeenCalledTimes(3);
    expect(putPresignedObjectMock).toHaveBeenCalledTimes(3);
  });

  it("缩略图加载失败时回退到原图预签名地址", async () => {
    const asset: UploadedMedia = {
      assetId: "asset-1",
      mediaType: "IMAGE",
      rawUrl: "https://object-storage.test/asset-1/original.png?X-Amz-Signature=raw",
      thumbUrl: "https://object-storage.test/asset-1/thumb.jpg?X-Amz-Signature=thumb",
      coverUrl: null,
      playMode: "IMAGE",
      width: 100,
      height: 100,
    };
    renderUploader([asset]);
    const image = screen.getByRole("img", { name: "第 1 张图片" });

    expect(image.getAttribute("src")).toBe(asset.thumbUrl);
    await fireEvent.error(image);

    await waitFor(() => expect(image.getAttribute("src")).toBe(asset.rawUrl));
  });

  it("直传失败后重试会申请新上传会话并完成确认拿到正式 assetId", async () => {
    createMediaUploadMock
      .mockReset()
      .mockResolvedValueOnce(uploadAuthorization("session-old"))
      .mockResolvedValueOnce(uploadAuthorization("session-new"));
    putPresignedObjectMock
      .mockReset()
      .mockRejectedValueOnce(new Error("对象存储返回 HTTP 403"))
      .mockResolvedValueOnce(undefined);
    const result = renderUploader();

    await pickFiles(result.container, [new File(["a"], "retry.png", { type: "image/png" })]);
    const retry = await screen.findByRole("button", { name: "重试上传 retry.png" });
    await fireEvent.click(retry);

    await waitFor(() => {
      const updates = result.emitted("update:modelValue");
      const latestEvent = updates?.at(-1) as [UploadedMedia[]] | undefined;
      expect(latestEvent?.[0].map((asset) => asset.assetId)).toEqual(["asset-new"]);
    });
    expect(createMediaUploadMock).toHaveBeenCalledTimes(2);
    expect(completeMediaUploadMock).toHaveBeenCalledTimes(1);
    expect(completeMediaUploadMock).toHaveBeenCalledWith("session-new", expect.anything());
  });
});
