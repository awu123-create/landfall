import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { createPinia } from "pinia";
import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/vue";
import { afterEach, describe, expect, it, vi } from "vitest";
import type { UploadLimits } from "../models";
import { FALLBACK_LIMITS } from "../validation";

// 只替换探测函数：时长判定与格式化仍走真实实现
vi.mock("../video-duration", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../video-duration")>();
  return { ...actual, probeVideoDuration: vi.fn(async () => 120) };
});

import MediaUploader from "../MediaUploader.vue";

const limits: UploadLimits = {
  ...FALLBACK_LIMITS,
  maxVideoDurationSeconds: 60,
  maxVideoBytes: 10 * 1024 * 1024,
  maxImageBytes: 10 * 1024 * 1024,
};

function renderUploader() {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false }, mutations: { retry: false } },
  });
  return render(MediaUploader, {
    props: { modelValue: [], limits },
    global: { plugins: [createPinia(), [VueQueryPlugin, { queryClient }]] },
  });
}

function pickFile(container: Element, file: File): Promise<unknown> {
  const input = container.querySelector('input[type="file"]');
  if (!(input instanceof HTMLInputElement)) {
    throw new Error("file input not found");
  }
  Object.defineProperty(input, "files", { value: [file], configurable: true });
  return fireEvent.change(input);
}

afterEach(() => {
  cleanup();
});

describe("MediaUploader", () => {
  it("视频超过时长上限时拦截并提示，不进入上传流程", async () => {
    const { container } = renderUploader();
    const file = new File([new Uint8Array(8)], "long.mp4", { type: "video/mp4" });

    await pickFile(container, file);

    await waitFor(() => {
      expect(screen.getByRole("alert").textContent).toContain("超过 60 秒上限");
    });
  });

  it("不支持的格式在选择阶段就被拒绝", async () => {
    const { container } = renderUploader();
    const file = new File([new Uint8Array(8)], "anim.gif", { type: "image/gif" });

    await pickFile(container, file);

    await waitFor(() => {
      expect(screen.getByRole("alert").textContent).toContain("仅支持");
    });
  });
});
