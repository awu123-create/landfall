/** 媒体形态与播放模式，与后端 `media_assets.media_type` / `play_mode` 对齐。 */
export type MediaAssetKind = "IMAGE" | "VIDEO";
export type MediaPlayMode = "IMAGE" | "RANGE" | "HLS";

/** 上传成功（UNBOUND）的素材；发布/编辑时以 assetId 绑定到作品。 */
export interface UploadedMedia {
  assetId: string;
  mediaType: MediaAssetKind;
  rawUrl: string;
  coverUrl: string | null;
  playMode: MediaPlayMode;
  width: number | null;
  height: number | null;
}

/** 播放/展示所需的最小媒体视图，结构上兼容详情接口的 `PostMediaItem`。 */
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

/** 单个文件的上传任务：先本地预览，成功后由父表单收进 `UploadedMedia[]`。 */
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
