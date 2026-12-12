import { PROBE_TIMEOUT_MS } from "./video-duration";

const THUMBNAIL_MAX_EDGE = 640;
const JPEG_QUALITY = 0.82;

export interface DerivedMedia {
  width: number | null;
  height: number | null;
  durationSeconds: number | null;
  derivedBlob: Blob | null;
}

function emptyDerivedMedia(): DerivedMedia {
  return { width: null, height: null, durationSeconds: null, derivedBlob: null };
}

async function renderDerivedJpeg(
  source: CanvasImageSource,
  width: number,
  height: number,
): Promise<Blob | null> {
  try {
    const scale = Math.min(1, THUMBNAIL_MAX_EDGE / Math.max(width, height));
    const canvas = document.createElement("canvas");
    canvas.width = Math.max(1, Math.round(width * scale));
    canvas.height = Math.max(1, Math.round(height * scale));
    const context = canvas.getContext("2d");
    if (!context) return null;

    // 透明 PNG 直接转 JPEG 会变成黑底，先铺白底再绘制。
    context.fillStyle = "#ffffff";
    context.fillRect(0, 0, canvas.width, canvas.height);
    context.drawImage(source, 0, 0, canvas.width, canvas.height);
    return await new Promise<Blob | null>((resolve) => {
      canvas.toBlob(resolve, "image/jpeg", JPEG_QUALITY);
    });
  } catch {
    return null;
  }
}

async function deriveImage(file: File): Promise<DerivedMedia> {
  if (typeof createImageBitmap !== "function") return emptyDerivedMedia();

  let bitmap: ImageBitmap | null = null;
  try {
    bitmap = await createImageBitmap(file);
    const derivedBlob = await renderDerivedJpeg(bitmap, bitmap.width, bitmap.height);
    if (!derivedBlob) return emptyDerivedMedia();
    return {
      width: bitmap.width,
      height: bitmap.height,
      durationSeconds: null,
      derivedBlob,
    };
  } catch {
    return emptyDerivedMedia();
  } finally {
    bitmap?.close();
  }
}

function deriveVideo(file: File): Promise<DerivedMedia> {
  return new Promise((resolve) => {
    let metadata = emptyDerivedMedia();
    let objectUrl: string;
    try {
      objectUrl = URL.createObjectURL(file);
    } catch {
      resolve(metadata);
      return;
    }

    const video = document.createElement("video");
    let settled = false;
    let captureStarted = false;

    const finish = (result: DerivedMedia): void => {
      if (settled) return;
      settled = true;
      clearTimeout(timer);
      video.onloadstart = null;
      video.onloadedmetadata = null;
      video.onloadeddata = null;
      video.onseeked = null;
      video.onerror = null;
      video.removeAttribute("src");
      URL.revokeObjectURL(objectUrl);
      resolve(result);
    };

    const captureCover = async (): Promise<void> => {
      if (captureStarted || settled) return;
      captureStarted = true;
      if (metadata.width === null || metadata.height === null) {
        finish(metadata);
        return;
      }
      const derivedBlob = await renderDerivedJpeg(video, metadata.width, metadata.height);
      finish({ ...metadata, derivedBlob });
    };

    const timer = setTimeout(() => finish(metadata), PROBE_TIMEOUT_MS);
    video.preload = "auto";
    video.muted = true;
    video.onloadedmetadata = () => {
      metadata = {
        width: video.videoWidth > 0 ? video.videoWidth : null,
        height: video.videoHeight > 0 ? video.videoHeight : null,
        durationSeconds:
          Number.isFinite(video.duration) && video.duration > 0 ? video.duration : null,
        derivedBlob: null,
      };
      video.onloadeddata = () => void captureCover();
      video.onseeked = () => void captureCover();

      if (video.readyState >= HTMLMediaElement.HAVE_CURRENT_DATA) {
        void captureCover();
        return;
      }
      try {
        if (metadata.durationSeconds !== null && metadata.durationSeconds > 0) {
          video.currentTime = Math.min(0.1, metadata.durationSeconds / 2);
        }
      } catch {
        finish(metadata);
      }
    };
    video.onerror = () => finish(metadata);
    video.src = objectUrl;
  });
}

/** 浏览器缺少解码器或 Canvas 时返回空派生结果，由原文件直传继续完成上传。 */
export async function deriveMedia(file: File): Promise<DerivedMedia> {
  try {
    if (file.type === "image/jpeg" || file.type === "image/png") {
      return await deriveImage(file);
    }
    if (file.type === "video/mp4") return await deriveVideo(file);
  } catch {
    return emptyDerivedMedia();
  }
  return emptyDerivedMedia();
}
