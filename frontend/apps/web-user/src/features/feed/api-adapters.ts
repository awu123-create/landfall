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

/** 契约里 contentType 是字符串枚举，转成前端的字面量联合；未知值按纯文本兜底。 */
function toContentType(raw: string): PostContentType {
  return raw === "IMAGE" || raw === "VIDEO" ? raw : "TEXT";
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
    mediaType: dto.mediaType === "VIDEO" ? "VIDEO" : "IMAGE",
    rawUrl: dto.rawUrl,
    coverUrl: dto.coverUrl ?? null,
    hlsUrl: dto.hlsUrl ?? null,
    playMode: dto.playMode === "HLS" || dto.playMode === "RANGE" ? dto.playMode : "IMAGE",
    width: dto.width ?? null,
    height: dto.height ?? null,
    durationSeconds: dto.durationSeconds ?? null,
  };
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
    visibility:
      dto.visibility === "FRIENDS" || dto.visibility === "PRIVATE" ? dto.visibility : "PUBLIC",
    status: dto.status === "TAKEDOWN" || dto.status === "DELETED" ? dto.status : "PUBLISHED",
  };
}

export function toMyPostItems(items: MyPostSummaryResp[]): MyPostItem[] {
  return items.map(toMyPostItem);
}
