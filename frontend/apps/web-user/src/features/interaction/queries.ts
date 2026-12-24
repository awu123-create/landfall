import {
  batchStates,
  collect as collectPost,
  createComment,
  deleteComment,
  interactionState,
  like as likePost,
  likeComment,
  listComments,
  reportComment,
  myCollections,
  rate,
  ratingState,
  uncollect as uncollectPost,
  unlike as unlikePost,
  unlikeComment,
  type BatchInteractionStateResp,
  type CommentItemResp,
  type CommentLikeStateResp,
  type CreateCommentReq,
  type PageResultCommentItemResp,
  type PageResultMyCollectedPostRow,
  type PostInteractionStateResp,
  type PostRatingStateResp,
} from "@landfall/shared";
import {
  useInfiniteQuery,
  useMutation,
  useQuery,
  useQueryClient,
  type InfiniteData,
} from "@tanstack/vue-query";
import { computed, toValue, type MaybeRefOrGetter } from "vue";
import { feedKeys, isMockFeedEnabled } from "@/features/feed";
import { useAuthSessionStore } from "@/stores/auth-session";
import {
  mockComments,
  mockCreateComment,
  mockDeleteComment,
  mockInteractionState,
  mockRate,
  mockRatingState,
  mockReportComment,
  mockToggleCommentLike,
  toggleMockInteraction,
  type MockInteractionSeed,
} from "./mock-interaction";

export type InteractionAction = "like" | "unlike" | "collect" | "uncollect";

/** 评论排序：最新（时间倒序）与最热（点赞数倒序、时间倒序）。 */
export type CommentSort = "LATEST" | "HOT";

export const interactionKeys = {
  all: ["interaction"] as const,
  state: (postId: string) => [...interactionKeys.all, "state", postId] as const,
  rating: (postId: string) => [...interactionKeys.all, "rating", postId] as const,
  comments: (postId: string) => [...interactionKeys.all, "comments", postId] as const,
  rootComments: (postId: string, sort: CommentSort = "LATEST") =>
    [...interactionKeys.comments(postId), "roots", sort] as const,
  replies: (postId: string, rootId: string) =>
    [...interactionKeys.comments(postId), "replies", rootId] as const,
  batch: (postIds: string) => [...interactionKeys.all, "batch", postIds] as const,
  collectionsAll: () => [...interactionKeys.all, "collections"] as const,
  collections: () => [...interactionKeys.collectionsAll(), "infinite"] as const,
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
    onSuccess: (state, action) => {
      queryClient.setQueryData(interactionKeys.state(toValue(postId)), state);
      if (!isMockFeedEnabled()) {
        void queryClient.invalidateQueries({ queryKey: feedKeys.detail(toValue(postId)) });
      }
      if (action === "collect" || action === "uncollect") {
        void queryClient.invalidateQueries({ queryKey: interactionKeys.collectionsAll() });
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

/** 一级评论无限分页（含前两条回复预览）；sort 默认最新，可切最热。 */
export function useCommentsQuery(
  postId: MaybeRefOrGetter<string>,
  sort: MaybeRefOrGetter<CommentSort> = "LATEST",
) {
  return useInfiniteQuery({
    queryKey: computed(() => interactionKeys.rootComments(toValue(postId), toValue(sort))),
    initialPageParam: 1,
    queryFn: ({ pageParam }): Promise<PageResultCommentItemResp> => {
      const id = toValue(postId);
      if (isMockFeedEnabled()) {
        return Promise.resolve(mockComments(id, { page: pageParam, sort: toValue(sort) }));
      }
      return listComments(id, {
        page: pageParam,
        pageSize: 20,
        sort: toValue(sort),
      }) as unknown as Promise<PageResultCommentItemResp>;
    },
    getNextPageParam: (lastPage, allPages) => (lastPage.hasMore ? allPages.length + 1 : undefined),
    enabled: computed(() => Boolean(toValue(postId))),
  });
}

/** 展开某个一级评论下的回复；未展开时 rootId 为空，严禁发请求。 */
export function useRepliesQuery(
  postId: MaybeRefOrGetter<string>,
  rootId: MaybeRefOrGetter<string>,
) {
  return useInfiniteQuery({
    queryKey: computed(() => interactionKeys.replies(toValue(postId), toValue(rootId))),
    initialPageParam: 1,
    queryFn: ({ pageParam }): Promise<PageResultCommentItemResp> => {
      const id = toValue(postId);
      if (isMockFeedEnabled()) {
        return Promise.resolve(mockComments(id, { rootId: toValue(rootId), page: pageParam }));
      }
      return listComments(id, {
        rootId: toValue(rootId),
        page: pageParam,
        pageSize: 20,
      }) as unknown as Promise<PageResultCommentItemResp>;
    },
    getNextPageParam: (lastPage, allPages) => (lastPage.hasMore ? allPages.length + 1 : undefined),
    enabled: computed(() => Boolean(toValue(postId)) && Boolean(toValue(rootId))),
  });
}

/** 发表评论/回复：成功后失效评论列表与详情统计。 */
export function useCreateCommentMutation(postId: MaybeRefOrGetter<string>) {
  const queryClient = useQueryClient();

  return useMutation({
    onMutate: () => ({ submittedPostId: toValue(postId) }),
    mutationFn: (req: CreateCommentReq): Promise<CommentItemResp> => {
      const id = toValue(postId);
      return isMockFeedEnabled()
        ? Promise.resolve(mockCreateComment(id, req))
        : createComment(id, req);
    },
    onSuccess: (_created, _req, context) => {
      // 失效请求发起时的那篇作品：切帖后迟到的响应不能失效新帖缓存。
      const id = context.submittedPostId;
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
    onMutate: () => ({ submittedPostId: toValue(postId) }),
    mutationFn: (commentId: string): Promise<void> => {
      if (isMockFeedEnabled()) {
        mockDeleteComment(toValue(postId), commentId);
        return Promise.resolve();
      }
      return deleteComment(commentId) as unknown as Promise<void>;
    },
    onSuccess: (_result, _commentId, context) => {
      const id = context.submittedPostId;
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

/** 「我的收藏」无限分页（仅本人）。 */
export function useMyCollectionsQuery() {
  const authSession = useAuthSessionStore();

  return useInfiniteQuery({
    queryKey: interactionKeys.collections(),
    initialPageParam: 1,
    queryFn: ({ pageParam, signal }): Promise<PageResultMyCollectedPostRow> => {
      if (isMockFeedEnabled()) {
        return Promise.resolve({
          items: [],
          page: pageParam,
          pageSize: 20,
          total: 0,
          hasMore: false,
        });
      }
      return myCollections({ page: pageParam, pageSize: 20 }, { signal });
    },
    getNextPageParam: (lastPage, allPages) => (lastPage.hasMore ? allPages.length + 1 : undefined),
    enabled: computed(() => Boolean(authSession.token)),
    meta: { requiresAuth: true },
  });
}

/** 收藏页取消后就地摘除，避免 OFFSET 后续页条目前移造成漏看。 */
export function useCollectionRemovalMutation() {
  const queryClient = useQueryClient();

  return useMutation({
    mutationFn: (postId: string): Promise<PostInteractionStateResp> => {
      if (isMockFeedEnabled()) {
        return Promise.resolve(toggleMockInteraction(postId, "uncollect"));
      }
      return uncollectPost(postId);
    },
    onSuccess: (state, postId) => {
      queryClient.setQueryData(interactionKeys.state(postId), state);
      queryClient.setQueryData<InfiniteData<PageResultMyCollectedPostRow>>(
        interactionKeys.collections(),
        (current) => {
          if (!current) return current;
          return {
            ...current,
            pages: current.pages.map((page) => ({
              ...page,
              items: page.items.filter((item) => item.postId !== postId),
              total: Math.max(0, page.total - 1),
            })),
          };
        },
      );
      void queryClient.invalidateQueries({ queryKey: interactionKeys.state(postId) });
      void queryClient.invalidateQueries({ queryKey: feedKeys.detail(postId) });
    },
  });
}

/** 评论点赞 / 取消点赞：成功后就地失效评论列表，让 likeCount 与 liked 同后端对齐。 */
export function useCommentLikeMutation(postId: MaybeRefOrGetter<string>) {
  const queryClient = useQueryClient();

  return useMutation({
    onMutate: () => ({ submittedPostId: toValue(postId) }),
    mutationFn: (input: { commentId: string; like: boolean }): Promise<CommentLikeStateResp> => {
      if (isMockFeedEnabled()) {
        return Promise.resolve(mockToggleCommentLike(toValue(postId), input.commentId, input.like));
      }
      return input.like ? likeComment(input.commentId) : unlikeComment(input.commentId);
    },
    onSuccess: (_state, _input, context) => {
      void queryClient.invalidateQueries({
        queryKey: interactionKeys.comments(context.submittedPostId),
      });
    },
  });
}

/** 举报评论：成功后失效评论缓存（后台举报计数变化）。 */
export function useCommentReportMutation(postId: MaybeRefOrGetter<string>) {
  const queryClient = useQueryClient();

  return useMutation({
    onMutate: () => ({ submittedPostId: toValue(postId) }),
    mutationFn: (input: { commentId: string; reason: string }): Promise<void> => {
      if (isMockFeedEnabled()) {
        mockReportComment(toValue(postId), input.commentId, input.reason);
        return Promise.resolve();
      }
      return reportComment(input.commentId, { reason: input.reason }) as unknown as Promise<void>;
    },
    onSuccess: (_result, _input, context) => {
      void queryClient.invalidateQueries({
        queryKey: interactionKeys.comments(context.submittedPostId),
      });
    },
  });
}
