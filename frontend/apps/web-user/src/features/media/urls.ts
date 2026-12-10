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

/**
 * 解析可展示地址：**已经是浏览器可直接访问的地址**（`data:` 内联图、`http(s)://` 外链）时原样使用，
 * 否则按上面的接口拼装。
 *
 * <p>真实后端的 `raw_url` 是存储层相对路径（以 `/` 开头），不可直接当 URL，因此这里只放行
 * `data:` 与 `http(s)://` 两种绝对形式；演示数据走 `data:` 分支，无需后端即可完整展示。
 */
export function resolveMediaUrl(
  item: { assetId: string; rawUrl?: string | null },
  variant: MediaStreamVariant = "raw",
): string {
  const raw = item.rawUrl;
  if (raw && /^(data:|https?:\/\/)/i.test(raw)) {
    return raw;
  }
  return mediaStreamUrl(item.assetId, variant);
}
