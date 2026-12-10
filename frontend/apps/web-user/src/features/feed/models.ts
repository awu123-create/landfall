/** 作品内容形态，与后端 `post_type` / 契约 `contentType` 保持一致。 */
export type PostContentType = "TEXT" | "IMAGE" | "VIDEO";

/** 发现流排序档位，与契约 `sort` 参数一致。 */
export type PostSortKey = "LATEST" | "HOT" | "TOP_RATED" | "RECOMMEND";

/** 封面宽高比。图文常见 1:1 / 3:4 / 4:5，视频封面 16:9 / 9:16；缺省按 4:5 渲染。 */
export type CoverAspect = "1:1" | "3:4" | "4:5" | "16:9" | "9:16";

export interface PostCardAuthor {
  userId: string;
  nickname: string;
  avatarUrl: string | null;
}

export interface PostCardStats {
  likeCount: number;
  collectCount: number;
  commentCount: number;
  ratingCount: number;
  ratingAvg: number;
}

/**
 * 信息流卡片的视图模型。
 *
 * 字段对应 `docs/standards/api-contract.md` 的 `PostSummaryResp`：后端接口就绪后，
 * 由页面壳把契约响应映射成本类型即可，组件本身不关心数据来自接口还是 mock。
 */
export interface PostCardItem {
  postId: string;
  title: string;
  /** 纯文本作品没有封面；图文取首图缩略图；视频取抽帧封面。 */
  coverUrl: string | null;
  contentType: PostContentType;
  author: PostCardAuthor;
  tags?: { tagId: string; name: string }[];
  stats: PostCardStats;
  /** ISO-8601 */
  createdAt: string;
  /** 纯文本作品的正文摘要，仅用于卡片展示。 */
  excerpt?: string;
  coverAspect?: CoverAspect;
}

export interface PostMediaItem {
  assetId: string;
  mediaType: "IMAGE" | "VIDEO";
  rawUrl: string;
  coverUrl: string | null;
  hlsUrl?: string | null;
  playMode: "IMAGE" | "RANGE" | "HLS";
  width?: number | null;
  height?: number | null;
  durationSeconds?: number | null;
}

export interface PostRatingSummary {
  avg: number;
  count: number;
}

/** 当前访问者的互动状态；游客或接口未接入时为 null。 */
export interface PostViewerState {
  /** 未接入的字段服务端返回 null，表示「不可知」；不要压成 false。 */
  liked: boolean | null;
  collected: boolean | null;
  followingAuthor: boolean | null;
  mutualFollow: boolean | null;
  myRating: number | null;
}

/** 详情页视图模型，对应契约里的 `PostDetailResp`。 */
export interface PostDetailItem extends PostCardItem {
  content: string;
  media: PostMediaItem[];
  rating: PostRatingSummary;
  currentUser: PostViewerState | null;
}

export type PostVisibility = "PUBLIC" | "FRIENDS" | "PRIVATE";

export type PostStatus = "PUBLISHED" | "TAKEDOWN" | "DELETED";

/**
 * 「我的作品」条目，对应契约里的 `MyPostSummaryResp`。
 * 比公开卡片多出 `visibility` 与 `status`，让作者能区分可见范围与治理状态。
 */
export interface MyPostItem extends PostCardItem {
  visibility: PostVisibility;
  status: PostStatus;
}
