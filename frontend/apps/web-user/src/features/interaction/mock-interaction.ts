/**
 * 演示模式下的互动状态（不连后端）。
 *
 * <p>与 `features/feed/mock-posts.ts` 配合：离线演示时点赞/收藏、评分与评论都走本模块内存状态，
 * 避免没有后端时打真实接口报错；评分数值以详情页 `post.stats` 为初始值。
 */

import type {
  CommentItemResp,
  CreateCommentReq,
  PageResultCommentItemResp,
  PostInteractionStateResp,
  PostRatingStateResp,
} from "@landfall/shared";

export interface MockInteractionSeed {
  likeCount?: number;
  collectCount?: number;
}

export type MockInteractionAction = "like" | "unlike" | "collect" | "uncollect";

const states = new Map<string, PostInteractionStateResp>();
const ratings = new Map<string, { sum: number; count: number; myScore: number | undefined }>();
const comments = new Map<string, CommentItemResp[]>();
let nextCommentId = 0;

export function mockInteractionState(
  postId: string,
  seed?: MockInteractionSeed,
): PostInteractionStateResp {
  const existing = states.get(postId);
  if (existing) {
    return existing;
  }
  const initial: PostInteractionStateResp = {
    liked: false,
    likeCount: seed?.likeCount ?? 0,
    collected: false,
    collectCount: seed?.collectCount ?? 0,
  };
  states.set(postId, initial);
  return initial;
}

export function toggleMockInteraction(
  postId: string,
  action: MockInteractionAction,
  seed?: MockInteractionSeed,
): PostInteractionStateResp {
  const current = mockInteractionState(postId, seed);
  const next: PostInteractionStateResp = { ...current };
  switch (action) {
    case "like":
      if (!current.liked) {
        next.liked = true;
        next.likeCount = current.likeCount + 1;
      }
      break;
    case "unlike":
      if (current.liked) {
        next.liked = false;
        next.likeCount = Math.max(0, current.likeCount - 1);
      }
      break;
    case "collect":
      if (!current.collected) {
        next.collected = true;
        next.collectCount = current.collectCount + 1;
      }
      break;
    case "uncollect":
      if (current.collected) {
        next.collected = false;
        next.collectCount = Math.max(0, current.collectCount - 1);
      }
      break;
  }
  states.set(postId, next);
  return next;
}

export function mockRatingState(postId: string): PostRatingStateResp {
  const rating = ratings.get(postId);
  if (!rating) {
    return { avg: 0, count: 0 };
  }
  return {
    avg: rating.count === 0 ? 0 : Math.round((rating.sum / rating.count) * 100) / 100,
    count: rating.count,
    myScore: rating.myScore,
  };
}

export function mockRate(postId: string, score: number): PostRatingStateResp {
  const current = ratings.get(postId) ?? { sum: 0, count: 0, myScore: undefined };
  const nextSum =
    current.myScore === undefined ? current.sum + score : current.sum - current.myScore + score;
  ratings.set(postId, {
    sum: nextSum,
    count: current.myScore === undefined ? current.count + 1 : current.count,
    myScore: score,
  });
  return mockRatingState(postId);
}

export function mockComments(
  postId: string,
  params: { rootId?: string; page?: number; sort?: "LATEST" | "HOT" },
): PageResultCommentItemResp {
  const all = comments.get(postId) ?? [];
  const page = params.page ?? 1;
  if (params.rootId) {
    const items = all.filter((item) => item.rootId === params.rootId);
    return { items, page: 1, pageSize: 20, total: items.length, hasMore: false };
  }
  const roots = all
    .filter((item) => !item.rootId)
    .map((root) => {
      const rootReplies = all.filter((item) => item.rootId === root.commentId);
      return {
        ...root,
        replyCount: rootReplies.length,
        replies: rootReplies.slice(0, 2),
      };
    });
  const ordered =
    params.sort === "HOT"
      ? [...roots].sort((a, b) => (b.likeCount ?? 0) - (a.likeCount ?? 0))
      : roots;
  return { items: ordered, page, pageSize: 20, total: ordered.length, hasMore: false };
}

export function mockCreateComment(postId: string, req: CreateCommentReq): CommentItemResp {
  const all = comments.get(postId) ?? [];
  const parent = req.parentId ? all.find((item) => item.commentId === req.parentId) : undefined;
  const item: CommentItemResp = {
    commentId: `mock-comment-${Date.now()}-${++nextCommentId}`,
    postId,
    userId: "mock-user",
    nickname: "我",
    content: req.content,
    createdAt: new Date().toISOString(),
    rootId: parent ? (parent.rootId ?? parent.commentId) : undefined,
    replyToNickname: parent?.nickname,
    replyCount: 0,
    likeCount: 0,
    liked: false,
    replies: [],
  };
  if (item.rootId) {
    const root = all.find((comment) => comment.commentId === item.rootId);
    if (root) root.replyCount = (root.replyCount ?? 0) + 1;
  }
  comments.set(postId, [item, ...all]);
  return item;
}

export function mockDeleteComment(postId: string, commentId: string): void {
  const all = comments.get(postId) ?? [];
  const target = all.find((item) => item.commentId === commentId);
  if (target?.rootId) {
    const root = all.find((item) => item.commentId === target.rootId);
    if (root) root.replyCount = Math.max(0, (root.replyCount ?? 0) - 1);
  }
  comments.set(
    postId,
    all.filter((item) => item.commentId !== commentId),
  );
}

/** 演示模式：切换某条评论的点赞状态，返回最新 likeCount / liked。 */
export function mockToggleCommentLike(
  postId: string,
  commentId: string,
  like: boolean,
): { likeCount: number; liked: boolean } {
  const all = comments.get(postId) ?? [];
  // 存储层是扁平列表，但根评论的 replies 预览也持有同一批对象；两处都查，避免只命中预览副本。
  const target = all
    .flatMap((item) => [item, ...(item.replies ?? [])])
    .find((item) => item.commentId === commentId);
  if (!target) {
    return { likeCount: 0, liked: false };
  }
  const current = target.likeCount ?? 0;
  const nextLiked = like;
  const nextCount = like
    ? target.liked
      ? current
      : current + 1
    : target.liked
      ? Math.max(0, current - 1)
      : current;
  target.liked = nextLiked;
  target.likeCount = nextCount;
  return { likeCount: nextCount, liked: nextLiked };
}

/** 演示模式：举报评论（只做本地空实现，无需返回统计）。 */
export function mockReportComment(_postId: string, _commentId: string, _reason: string): void {}
