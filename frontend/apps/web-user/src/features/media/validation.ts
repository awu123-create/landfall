import type { UploadLimits } from "./models";

/** 配置接口不可用时的兜底阈值，与后端 `application.yml` 默认值一致。 */
export const FALLBACK_LIMITS: UploadLimits = {
  maxImageBytes: 50 * 1024 * 1024,
  maxVideoBytes: 50 * 1024 * 1024,
  maxImagesPerPost: 9,
  allowedImageTypes: ["image/jpeg", "image/png"],
  allowedVideoTypes: ["video/mp4"],
  maxVideoDurationSeconds: 60,
};

export interface SelectionContext {
  imageCount: number;
  hasVideo: boolean;
}

export function formatBytes(bytes: number): string {
  if (bytes >= 1024 * 1024) return `${Math.round(bytes / (1024 * 1024))}MB`;
  if (bytes >= 1024) return `${Math.round(bytes / 1024)}KB`;
  return `${bytes}B`;
}

function mimeLabel(mimeTypes: string[]): string {
  return mimeTypes.map((mime) => mime.slice(mime.indexOf("/") + 1).toUpperCase()).join(" / ");
}

/**
 * 选文件后的同步预检：形态互斥、数量上限、单文件大小、MIME 白名单。
 *
 * <p>返回错误文案，通过返回 null。视频时长需要异步读元数据，不在这里判断。
 */
export function validateFiles(
  files: File[],
  context: SelectionContext,
  limits: UploadLimits,
): string | null {
  if (files.length === 0) return null;

  const images = files.filter((file) => limits.allowedImageTypes.includes(file.type));
  const videos = files.filter((file) => limits.allowedVideoTypes.includes(file.type));
  if (images.length + videos.length !== files.length) {
    return `仅支持 ${mimeLabel(limits.allowedImageTypes)} 图片或 ${mimeLabel(limits.allowedVideoTypes)} 视频`;
  }

  if (videos.length > 0) {
    if (images.length > 0 || videos.length > 1 || context.imageCount > 0 || context.hasVideo) {
      return "作品只能发布 1 个视频或 1~9 张图片，不能混排";
    }
  }
  if (images.length > 0 && context.hasVideo) {
    return "已选择视频，不能继续添加图片";
  }
  if (context.imageCount + images.length > limits.maxImagesPerPost) {
    return `最多上传 ${limits.maxImagesPerPost} 张图片`;
  }

  for (const file of files) {
    const isVideo = limits.allowedVideoTypes.includes(file.type);
    const maxBytes = isVideo ? limits.maxVideoBytes : limits.maxImageBytes;
    if (file.size > maxBytes) {
      return `${file.name} 超过 ${formatBytes(maxBytes)} 上限`;
    }
  }
  return null;
}
