/** 媒体形态与播放模式，与后端 `media_assets.media_type` / `play_mode` 对齐。 */
export type MediaAssetKind = "IMAGE" | "VIDEO";
export type MediaPlayMode = "IMAGE" | "RANGE" | "HLS";

/** 上传完成（UNBOUND）或编辑回显的媒体素材；所有 URL 均为对象存储限时预签名读取地址。 */
export interface UploadedMedia {
  assetId: string;
  mediaType: MediaAssetKind;
  rawUrl: string;
  thumbUrl: string | null;
  coverUrl: string | null;
  playMode: MediaPlayMode;
  width: number | null;
  height: number | null;
}

/** 播放/展示所需的最小媒体视图，结构上兼容详情接口的 `PostMediaResp`。 */
export interface PlayableMedia {
  assetId: string;
  mediaType: MediaAssetKind;
  rawUrl: string;
  coverUrl: string | null;
  hlsUrl?: string | null;
  playMode: MediaPlayMode;
}

/** 上传阈值，来自 `GET /api/v1/public/config/media`，不在前端硬编码。 */
export interface UploadLimits {
  maxImageBytes: number;
  maxVideoBytes: number;
  maxImagesPerPost: number;
  allowedImageTypes: string[];
  allowedVideoTypes: string[];
  maxVideoDurationSeconds: number;
}

/** 单个文件的上传任务：先本地预览与直传对象存储，完成后收进 `UploadedMedia[]`。 */
export interface MediaUploadTask {
  localId: string;
  fileName: string;
  previewUrl: string;
  isVideo: boolean;
  status: "UPLOADING" | "DONE" | "FAILED";
  progress: number;
  error: string | null;
}

/** hls.js 的最小可用形状；组件通过 `hlsLoader` 注入，单测可替换为替身。 */
export interface HlsInstance {
  attachMedia: (element: HTMLVideoElement) => void;
  loadSource: (source: string) => void;
  destroy: () => void;
}

export interface HlsModule {
  isSupported: () => boolean;
  new (config?: Record<string, unknown>): HlsInstance;
}
