import type {
  MyPostSummaryResp,
  PostAuthorResp,
  PostDetailResp,
  PostMediaResp,
  PostStatsResp,
  PostSummaryResp,
  PostViewerStateResp,
} from "@landfall/shared";
import type {
  MyPostItem,
  PostCardItem,
  PostContentType,
  PostDetailItem,
  PostMediaItem,
} from "./models";

/** 在 API 边界校验封闭值域，避免把后端契约漂移静默渲染成另一种作品。 */
function toContentType(raw: string): PostContentType {
  if (raw === "TEXT" || raw === "IMAGE" || raw === "VIDEO") return raw;
  throw new Error(`未知作品内容形态：${raw}`);
}

function toAuthor(dto: PostAuthorResp) {
  return { userId: dto.userId, nickname: dto.nickname, avatarUrl: dto.avatarUrl ?? null };
}

function toStats(dto: PostStatsResp) {
  return {
    likeCount: dto.likeCount,
    collectCount: dto.collectCount,
    commentCount: dto.commentCount,
    ratingCount: dto.ratingCount,
    ratingAvg: Number(dto.ratingAvg),
  };
}

function toTags(dto: { tagId: string; name: string }[]) {
  return dto.map((tag) => ({ tagId: tag.tagId, name: tag.name }));
}

function toMedia(dto: PostMediaResp): PostMediaItem {
  return {
    assetId: dto.assetId,
    mediaType: toMediaType(dto.mediaType),
    rawUrl: dto.rawUrl,
    coverUrl: dto.coverUrl ?? null,
    hlsUrl: dto.hlsUrl ?? null,
    playMode: toPlayMode(dto.playMode),
    width: dto.width ?? null,
    height: dto.height ?? null,
    durationSeconds: dto.durationSeconds ?? null,
  };
}

function toMediaType(raw: string): PostMediaItem["mediaType"] {
  if (raw === "IMAGE" || raw === "VIDEO") return raw;
  throw new Error(`未知媒体类型：${raw}`);
}

function toPlayMode(raw: string): PostMediaItem["playMode"] {
  if (raw === "IMAGE" || raw === "HLS" || raw === "RANGE") return raw;
  throw new Error(`未知媒体播放模式：${raw}`);
}

function toVisibility(raw: string): MyPostItem["visibility"] {
  if (raw === "PUBLIC" || raw === "FRIENDS" || raw === "PRIVATE") return raw;
  throw new Error(`未知作品可见范围：${raw}`);
}

function toStatus(raw: string): MyPostItem["status"] {
  if (raw === "PUBLISHED" || raw === "TAKEDOWN" || raw === "DELETED") return raw;
  throw new Error(`未知作品状态：${raw}`);
}

/** 互动状态里未接入的字段服务端给 null，前端保留 null 表示「不可知」，不要压成 false。 */
function toViewerState(dto: PostViewerStateResp) {
  return {
    liked: dto.liked ?? null,
    collected: dto.collected ?? null,
    followingAuthor: dto.followingAuthor ?? null,
    mutualFollow: dto.mutualFollow ?? null,
    myRating: dto.myRating ?? null,
  };
}

export function toCardItem(dto: PostSummaryResp): PostCardItem {
  return {
    postId: dto.postId,
    title: dto.title,
    coverUrl: dto.coverUrl ?? null,
    contentType: toContentType(dto.contentType),
    author: toAuthor(dto.author),
    tags: toTags(dto.tags),
    stats: toStats(dto.stats),
    createdAt: dto.createdAt,
  };
}

export function toCardItems(items: PostSummaryResp[]): PostCardItem[] {
  return items.map(toCardItem);
}

export function toDetailItem(dto: PostDetailResp): PostDetailItem {
  return {
    postId: dto.postId,
    title: dto.title,
    coverUrl: dto.coverUrl ?? null,
    contentType: toContentType(dto.contentType),
    author: toAuthor(dto.author),
    tags: toTags(dto.tags),
    stats: toStats(dto.stats),
    createdAt: dto.createdAt,
    content: dto.content,
    media: dto.media.map(toMedia),
    rating: { avg: Number(dto.rating.avg), count: dto.rating.count },
    currentUser: dto.currentUser ? toViewerState(dto.currentUser) : null,
  };
}

export function toMyPostItem(dto: MyPostSummaryResp): MyPostItem {
  return {
    postId: dto.postId,
    title: dto.title,
    coverUrl: dto.coverUrl ?? null,
    contentType: toContentType(dto.contentType),
    author: toAuthor(dto.author),
    tags: toTags(dto.tags),
    stats: toStats(dto.stats),
    createdAt: dto.createdAt,
    visibility: toVisibility(dto.visibility),
    status: toStatus(dto.status),
  };
}

export function toMyPostItems(items: MyPostSummaryResp[]): MyPostItem[] {
  return items.map(toMyPostItem);
}
