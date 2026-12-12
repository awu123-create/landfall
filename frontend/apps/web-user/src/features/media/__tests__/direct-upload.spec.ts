import type { PresignedUploadTargetResp } from "@landfall/shared";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { computeSha256Hex, putPresignedObject } from "../direct-upload";

class FakeXMLHttpRequest {
  static instances: FakeXMLHttpRequest[] = [];

  method = "";
  url = "";
  async = false;
  timeout = 0;
  withCredentials = true;
  status = 0;
  requestHeaders: Record<string, string> = {};
  body: Blob | null = null;
  upload = {
    onprogress: null as ((event: ProgressEvent) => void) | null,
  };
  onload: (() => void) | null = null;
  onerror: (() => void) | null = null;
  ontimeout: (() => void) | null = null;
  onabort: (() => void) | null = null;

  constructor() {
    FakeXMLHttpRequest.instances.push(this);
  }

  open(method: string, url: string, async: boolean): void {
    this.method = method;
    this.url = url;
    this.async = async;
  }

  setRequestHeader(name: string, value: string): void {
    this.requestHeaders[name] = value;
  }

  send(body: Blob): void {
    this.body = body;
  }

  respond(status: number): void {
    this.status = status;
    this.onload?.();
  }
}

const target: PresignedUploadTargetResp = {
  method: "PUT",
  url: "https://object-storage.test/media/asset-1?X-Amz-Signature=signed",
  expiresAt: "2026-01-01T00:00:00Z",
  headers: {
    "Content-Type": "image/png",
    "x-amz-content-sha256": "UNSIGNED-PAYLOAD",
    Host: "object-storage.test",
    "Content-Length": "3",
  },
};

function currentRequest(): FakeXMLHttpRequest {
  const request = FakeXMLHttpRequest.instances[0];
  if (!request) throw new Error("XMLHttpRequest was not created");
  return request;
}

beforeEach(() => {
  FakeXMLHttpRequest.instances = [];
  vi.stubGlobal("XMLHttpRequest", FakeXMLHttpRequest);
});

afterEach(() => {
  vi.unstubAllGlobals();
});

describe("computeSha256Hex", () => {
  it("计算完整字节流的标准 SHA-256 小写十六进制摘要", async () => {
    // detect-secrets Hex High Entropy String 误报：固定字符串 "abc" 的 FIPS 180-4 标准 SHA-256 测试向量，非密钥。
    await expect(computeSha256Hex(new Blob(["abc"]))).resolves.toBe(
      "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", // pragma: allowlist secret
    );
  });
});

describe("putPresignedObject", () => {
  it("向预签名 PUT 地址原样发送签名头并上报字节进度", async () => {
    const body = new Blob(["abc"], { type: "image/png" });
    const onProgress = vi.fn();
    const promise = putPresignedObject(target, body, { onProgress, timeoutMs: 30_000 });
    const request = currentRequest();

    expect(request.method).toBe("PUT");
    expect(request.url).toBe(target.url);
    expect(request.async).toBe(true);
    expect(request.timeout).toBe(30_000);
    expect(request.withCredentials).toBe(false);
    expect(request.body).toBe(body);
    expect(request.requestHeaders).toEqual({
      "Content-Type": "image/png",
      "x-amz-content-sha256": "UNSIGNED-PAYLOAD",
    });
    expect(request.requestHeaders.Authorization).toBeUndefined();

    request.upload.onprogress?.(new ProgressEvent("progress", { loaded: 2, total: 3 }));
    expect(onProgress).toHaveBeenCalledWith(2, 3);

    request.respond(200);
    await expect(promise).resolves.toBeUndefined();
  });

  it("对象存储返回 403 时显式拒绝", async () => {
    const promise = putPresignedObject(target, new Blob(["abc"]));
    currentRequest().respond(403);

    await expect(promise).rejects.toThrow("HTTP 403");
  });
});
