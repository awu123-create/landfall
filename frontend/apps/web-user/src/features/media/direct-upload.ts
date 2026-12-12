import type { PresignedUploadTargetResp } from "@landfall/shared";

const DEFAULT_UPLOAD_TIMEOUT_MS = 120_000;
const SKIPPED_REQUEST_HEADERS = new Set(["host", "content-length"]);

export interface PresignedUploadOptions {
  onProgress?: (loaded: number, total: number) => void;
  timeoutMs?: number;
}

export async function computeSha256Hex(blob: Blob): Promise<string> {
  const digest = await crypto.subtle.digest("SHA-256", await blob.arrayBuffer());
  return Array.from(new Uint8Array(digest), (byte) => byte.toString(16).padStart(2, "0")).join("");
}

export function putPresignedObject(
  target: PresignedUploadTargetResp,
  body: Blob,
  options: PresignedUploadOptions = {},
): Promise<void> {
  return new Promise((resolve, reject) => {
    const xhr = new XMLHttpRequest();
    xhr.open(target.method, target.url, true);
    xhr.timeout = options.timeoutMs ?? DEFAULT_UPLOAD_TIMEOUT_MS;
    // 对象存储预签名 URL 已携带授权，不能混入应用会话 Cookie 或 Bearer 令牌。
    xhr.withCredentials = false;

    for (const [name, value] of Object.entries(target.headers)) {
      if (SKIPPED_REQUEST_HEADERS.has(name.toLowerCase())) continue;
      xhr.setRequestHeader(name, value);
    }

    xhr.upload.onprogress = (event) => {
      options.onProgress?.(event.loaded, event.total);
    };
    xhr.onload = () => {
      if (xhr.status >= 200 && xhr.status < 300) {
        resolve();
        return;
      }
      reject(new Error(`媒体直传失败：对象存储返回 HTTP ${xhr.status}`));
    };
    xhr.onerror = () => reject(new Error("媒体直传失败：无法连接对象存储"));
    xhr.ontimeout = () => reject(new Error("媒体直传超时，请重试"));
    xhr.onabort = () => reject(new Error("媒体直传已取消"));
    xhr.send(body);
  });
}
