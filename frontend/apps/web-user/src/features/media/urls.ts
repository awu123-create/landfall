/**
 * 静态媒体流的公开读取地址。
 *
 * <p>`media_assets.raw_url` 存的是**存储层相对路径**（如 `/images/<uuid>.jpg`），不是浏览器可直接访问的 URL；
 * 前端一律通过下面的接口拼装，避免把磁盘路径当 HTTP 路径用。
 */
export type MediaStreamVariant = "raw" | "thumb" | "cover";

export function mediaStreamUrl(assetId: string, variant: MediaStreamVariant = "raw"): string {
  return `/api/v1/public/media/${assetId}/${variant}`;
}
