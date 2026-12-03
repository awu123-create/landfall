/** 作品内容形态，与后端 `post_type` / 契约 `contentType` 保持一致。 */
export type PostContentType = "TEXT" | "IMAGE" | "VIDEO";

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
