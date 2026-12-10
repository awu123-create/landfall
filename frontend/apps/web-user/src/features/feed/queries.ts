import {
  getDetail,
  isApiError,
  listFeed,
  listFollowingFeed,
  listMine,
  search,
} from "@landfall/shared";
import { useInfiniteQuery, useQuery } from "@tanstack/vue-query";
import { computed, toValue, type MaybeRefOrGetter } from "vue";
import { toCardItems, toDetailItem, toMyPostItems } from "./api-adapters";
import { fetchDiscoverFeed, fetchMyPosts, fetchPostDetail, fetchSearch } from "./mock-posts";
import { isMockFeedEnabled } from "./mock-switch";
import type { MyPostItem, PostCardItem, PostDetailItem, PostSortKey } from "./models";
import type { PostSearchCriteria } from "./search-criteria";

/** 作品不存在或无权查看的业务码（契约 30001）。 */
const POST_NOT_FOUND_CODE = 30001;

const DEFAULT_PAGE_SIZE = 24;

/**
 * 层级 Query Key 工厂：所有信息流相关的缓存都挂在 `["feed"]` 下，
 * 写操作按层级失效即可联动刷新列表与详情。
 */
export const feedKeys = {
  all: ["feed"] as const,
  lists: () => [...feedKeys.all, "list"] as const,
  list: (params: Record<string, string>) => [...feedKeys.lists(), params] as const,
  details: () => [...feedKeys.all, "detail"] as const,
  detail: (postId: string) => [...feedKeys.details(), postId] as const,
  mine: () => [...feedKeys.all, "mine"] as const,
  search: (criteria: PostSearchCriteria) => [...feedKeys.all, "search", criteria] as const,
};

/** 发现流。演示开关开启时用本地演示数据，否则走真实接口。 */
export function useDiscoverQuery(sort: MaybeRefOrGetter<PostSortKey> = "LATEST") {
  return useInfiniteQuery({
    queryKey: computed(() => [...feedKeys.lists(), "infinite", { sort: toValue(sort) }] as const),
    initialPageParam: 1,
    queryFn: async ({ pageParam }) => {
      const current = toValue(sort);
      if (isMockFeedEnabled()) {
        // 演示数据一次给全，不再翻页。
        return { items: await fetchDiscoverFeed(current), hasMore: false };
      }
      const page = await listFeed({ page: pageParam, pageSize: DEFAULT_PAGE_SIZE, sort: current });
      return { items: toCardItems(page.items), hasMore: page.hasMore };
    },
    getNextPageParam: (lastPage, allPages) => (lastPage.hasMore ? allPages.length + 1 : undefined),
  });
}

/** 关注流：只出已关注作者的作品（互关作者的好友可见作品同样可见）。 */
export function useFollowingFeedQuery() {
  return useQuery<PostCardItem[]>({
    queryKey: feedKeys.list({ scope: "following" }),
    queryFn: async () =>
      toCardItems((await listFollowingFeed({ page: 1, pageSize: DEFAULT_PAGE_SIZE })).items),
  });
}
/**
 * 作品详情。
 *
 * <p>后端对「不存在」与「无权查看」统一返回 404 / 30001，这里把它转成 `null`，
 * 页面据此展示「作品不存在或无权查看」，而不是一条红色错误。
 */
export function usePostDetailQuery(postId: MaybeRefOrGetter<string>) {
  return useQuery<PostDetailItem | null>({
    queryKey: computed(() => feedKeys.detail(toValue(postId))),
    queryFn: async () => {
      if (isMockFeedEnabled()) {
        return fetchPostDetail(toValue(postId));
      }
      try {
        return toDetailItem(await getDetail(toValue(postId)));
      } catch (error) {
        if (isApiError(error) && error.code === POST_NOT_FOUND_CODE) {
          return null;
        }
        throw error;
      }
    },
    enabled: computed(() => Boolean(toValue(postId))),
    retry: false,
  });
}

/** 我的作品（含私密与已下架）。 */
export function useMyPostsQuery() {
  return useQuery<MyPostItem[]>({
    queryKey: feedKeys.mine(),
    queryFn: async () => {
      if (isMockFeedEnabled()) {
        return fetchMyPosts();
      }
      return toMyPostItems((await listMine({ page: 1, pageSize: 100 })).items);
    },
  });
}

/** 某个作者的作品（个人主页作品区）。 */
export function useAuthorPostsQuery(authorId: MaybeRefOrGetter<string>) {
  return useQuery<PostCardItem[]>({
    queryKey: computed(
      () => [...feedKeys.lists(), { authorId: toValue(authorId), sort: "LATEST" }] as const,
    ),
    queryFn: async () => {
      const page = await listFeed({
        authorId: toValue(authorId),
        page: 1,
        pageSize: DEFAULT_PAGE_SIZE,
      });
      return toCardItems(page.items);
    },
    enabled: computed(() => Boolean(toValue(authorId))),
  });
}

/** 多维检索。 */
export function useSearchQuery(
  criteria: MaybeRefOrGetter<PostSearchCriteria>,
  enabled: MaybeRefOrGetter<boolean>,
) {
  return useQuery<PostCardItem[]>({
    queryKey: computed(() => feedKeys.search(toValue(criteria))),
    queryFn: async () => {
      const current = toValue(criteria);
      if (isMockFeedEnabled()) {
        return fetchSearch(current);
      }
      const page = await search({
        keyword: current.keyword,
        tagIds: current.tagIds,
        from: current.from,
        to: current.to,
        contentType: current.contentType,
        sort: current.sort,
        page: 1,
        pageSize: DEFAULT_PAGE_SIZE,
      });
      return toCardItems(page.items);
    },
    enabled: computed(() => toValue(enabled)),
  });
}
