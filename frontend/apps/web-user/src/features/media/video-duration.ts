/** 容器元数据与真实时长常有 1 秒内误差，判定上限时留一点容差。 */
export const DURATION_TOLERANCE_SECONDS = 1;

export const PROBE_TIMEOUT_MS = 5000;

export function exceedsDurationLimit(durationSeconds: number, limitSeconds: number): boolean {
  if (!Number.isFinite(durationSeconds)) return false;
  return durationSeconds > limitSeconds + DURATION_TOLERANCE_SECONDS;
}

export function formatDuration(durationSeconds: number): string {
  const total = Math.max(0, Math.round(durationSeconds));
  const minutes = Math.floor(total / 60);
  const seconds = total % 60;
  return minutes > 0 ? `${minutes} 分 ${seconds} 秒` : `${seconds} 秒`;
}

/**
 * 读取本地视频时长。
 *
 * <p>浏览器无法解码、文件损坏或 5 秒内没有元数据时返回 `null`，由调用方放行：
 * 宁可让服务端兜底，也不要因为前端探测器失灵而阻止正常发布。
 */
export function probeVideoDuration(file: File): Promise<number | null> {
  return new Promise((resolve) => {
    const objectUrl = URL.createObjectURL(file);
    const video = document.createElement("video");
    let settled = false;

    const finish = (value: number | null): void => {
      if (settled) return;
      settled = true;
      clearTimeout(timer);
      video.removeAttribute("src");
      URL.revokeObjectURL(objectUrl);
      resolve(value);
    };

    const timer = setTimeout(() => finish(null), PROBE_TIMEOUT_MS);
    video.preload = "metadata";
    video.onloadedmetadata = () => finish(Number.isFinite(video.duration) ? video.duration : null);
    video.onerror = () => finish(null);
    video.src = objectUrl;
  });
}
