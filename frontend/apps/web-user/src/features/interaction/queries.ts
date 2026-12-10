import {
  batchStates,
  collect as collectPost,
  createComment,
  deleteComment,
  interactionState,
  like as likePost,
  listComments,
  myCollections,
  rate,
  ratingState,
  uncollect as uncollectPost,
  unlike as unlikePost,
  type BatchInteractionStateResp,
  type CommentItemResp,
  type CreateCommentReq,
  type PageResultCommentItemResp,
  type PageResultMyCollectedPostRow,
  type PostInteractionStateResp,
  type PostRatingStateResp,
} from "@landfall/shared";
import { useMutation, useQuery, useQueryClient } from "@tanstack/vue-query";
import { computed, toValue, type MaybeRefOrGetter } from "vue";
import { feedKeys, isMockFeedEnabled } from "@/features/feed";
import {
  mockComments,
  mockCreateComment,
  mockDeleteComment,
  mockInteractionState,
  mockRate,
  mockRatingState,
  toggleMockInteraction,
  type MockInteractionSeed,
} from "./mock-interaction";

export type InteractionAction = "like" | "unlike" | "collect" | "uncollect";

export const interactionKeys = {
  all: ["interaction"] as const,
  state: (postId: string) => [...interactionKeys.all, "state", postId] as const,
  rating: (postId: string) => [...interactionKeys.all, "rating", postId] as const,
  comments: (postId: string) => [...interactionKeys.all, "comments", postId] as const,
  rootComments: (postId: string) => [...interactionKeys.comments(postId), "roots"] as const,
  replies: (postId: string, rootId: string) =>
    [...interactionKeys.comments(postId), "replies", rootId] as const,
  batch: (postIds: string) => [...interactionKeys.all, "batch", postIds] as const,
  collections: (page: number) => [...interactionKeys.all, "collections", page] as const,
};

/** 作品互动状态：公开读接口，游客同样可读（liked / collected 恒为 false）。 */
export function useInteractionStateQuery(
  postId: MaybeRefOrGetter<string>,
  seed?: MaybeRefOrGetter<MockInteractionSeed | undefined>,
) {
  return useQuery({
    queryKey: computed(() => interactionKeys.state(toValue(postId))),
    queryFn: () => {
      const id = toValue(postId);
      if (isMockFeedEnabled()) {
        return Promise.resolve(mockInteractionState(id, toValue(seed)));
      }
      return interactionState(id);
    },
  });
}

/** 点赞/收藏写操作：后端返回最新状态，成功后就地回写详情页缓存。 */
export function useInteractionMutation(
  postId: MaybeRefOrGetter<string>,
  seed?: MaybeRefOrGetter<MockInteractionSeed | undefined>,
) {
  const queryClient = useQueryClient();

  return useMutation({
    mutationFn: (action: InteractionAction): Promise<PostInteractionStateResp> => {
      const id = toValue(postId);
      if (isMockFeedEnabled()) {
        return Promise.resolve(toggleMockInteraction(id, action, toValue(seed)));
      }
      switch (action) {
        case "like":
          return likePost(id);
        case "unlike":
          return unlikePost(id);
        case "collect":
          return collectPost(id);
        case "uncollect":
          return uncollectPost(id);
      }
    },
    onSuccess: (state) => {
      queryClient.setQueryData(interactionKeys.state(toValue(postId)), state);
      if (!isMockFeedEnabled()) {
        void queryClient.invalidateQueries({ queryKey: feedKeys.detail(toValue(postId)) });
      }
    },
  });
}

/** 评分状态：均分、人数与我的评分。 */
export function useRatingStateQuery(postId: MaybeRefOrGetter<string>) {
  return useQuery({
    queryKey: computed(() => interactionKeys.rating(toValue(postId))),
    queryFn: () => {
      const id = toValue(postId);
      return isMockFeedEnabled() ? Promise.resolve(mockRatingState(id)) : ratingState(id);
    },
  });
}

/** 打分/改分：成功后就地回写评分缓存并失效详情，均分立即刷新。 */
export function useRateMutation(postId: MaybeRefOrGetter<string>) {
  const queryClient = useQueryClient();

  return useMutation({
    mutationFn: (score: number): Promise<PostRatingStateResp> => {
      const id = toValue(postId);
      return isMockFeedEnabled() ? Promise.resolve(mockRate(id, score)) : rate(id, { score });
    },
    onSuccess: (state) => {
      queryClient.setQueryData(interactionKeys.rating(toValue(postId)), state);
      if (!isMockFeedEnabled()) {
        void queryClient.invalidateQueries({ queryKey: feedKeys.detail(toValue(postId)) });
      }
    },
  });
}

/** 一级评论分页（含前两条回复预览）。 */
export function useCommentsQuery(postId: MaybeRefOrGetter<string>, page: MaybeRefOrGetter<number>) {
  return useQuery({
    queryKey: computed(
      () => [...interactionKeys.rootComments(toValue(postId)), toValue(page)] as const,
    ),
    queryFn: (): Promise<PageResultCommentItemResp> => {
      const id = toValue(postId);
      const current = { page: toValue(page) };
      if (isMockFeedEnabled()) {
        return Promise.resolve(mockComments(id, current));
      }
      return listComments(id, current) as unknown as Promise<PageResultCommentItemResp>;
    },
  });
}

/** 展开某个一级评论下的回复。 */
export function useRepliesQuery(
  postId: MaybeRefOrGetter<string>,
  rootId: MaybeRefOrGetter<string>,
) {
  return useQuery({
    queryKey: computed(() => interactionKeys.replies(toValue(postId), toValue(rootId))),
    queryFn: (): Promise<PageResultCommentItemResp> => {
      const id = toValue(postId);
      if (isMockFeedEnabled()) {
        return Promise.resolve(mockComments(id, { rootId: toValue(rootId) }));
      }
      return listComments(id, {
        rootId: toValue(rootId),
      }) as unknown as Promise<PageResultCommentItemResp>;
    },
  });
}

/** 发表评论/回复：成功后失效评论列表与详情统计。 */
export function useCreateCommentMutation(postId: MaybeRefOrGetter<string>) {
  const queryClient = useQueryClient();

  return useMutation({
    mutationFn: (req: CreateCommentReq): Promise<CommentItemResp> => {
      const id = toValue(postId);
      return isMockFeedEnabled()
        ? Promise.resolve(mockCreateComment(id, req))
        : createComment(id, req);
    },
    onSuccess: () => {
      const id = toValue(postId);
      void queryClient.invalidateQueries({ queryKey: interactionKeys.comments(id) });
      if (!isMockFeedEnabled()) {
        void queryClient.invalidateQueries({ queryKey: feedKeys.detail(id) });
      }
    },
  });
}

/** 删除自己的评论。 */
export function useDeleteCommentMutation(postId: MaybeRefOrGetter<string>) {
  const queryClient = useQueryClient();

  return useMutation({
    mutationFn: (commentId: string): Promise<void> => {
      if (isMockFeedEnabled()) {
        mockDeleteComment(toValue(postId), commentId);
        return Promise.resolve();
      }
      return deleteComment(commentId) as unknown as Promise<void>;
    },
    onSuccess: () => {
      const id = toValue(postId);
      void queryClient.invalidateQueries({ queryKey: interactionKeys.comments(id) });
      if (!isMockFeedEnabled()) {
        void queryClient.invalidateQueries({ queryKey: feedKeys.detail(id) });
      }
    },
  });
}

/** 批量互动状态：列表页/卡片页一次拿多作品赞藏状态（最多 50 个）。 */
export function useInteractionStatesQuery(postIds: MaybeRefOrGetter<string[]>) {
  return useQuery({
    queryKey: computed(() => interactionKeys.batch(toValue(postIds).join(","))),
    enabled: computed(() => toValue(postIds).length > 0),
    queryFn: (): Promise<BatchInteractionStateResp[]> => {
      const ids = toValue(postIds);
      if (isMockFeedEnabled()) {
        return Promise.resolve(ids.map((postId) => ({ postId, ...mockInteractionState(postId) })));
      }
      return batchStates({ postIds: ids.join(",") });
    },
  });
}

/** 「我的收藏」作品分页（仅本人）。 */
export function useMyCollectionsQuery(page: MaybeRefOrGetter<number>) {
  return useQuery({
    queryKey: computed(() => interactionKeys.collections(toValue(page))),
    queryFn: (): Promise<PageResultMyCollectedPostRow> => {
      const current = toValue(page);
      if (isMockFeedEnabled()) {
        return Promise.resolve({
          items: [],
          page: current,
          pageSize: 20,
          total: 0,
          hasMore: false,
        });
      }
      return myCollections({ page: current });
    },
  });
}
