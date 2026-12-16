import {
  getDetail,
  isApiError,
  listFeed,
  listFollowingFeed,
  listHotTags,
  listMine,
  search,
} from "@landfall/shared";
import { useInfiniteQuery, useQuery } from "@tanstack/vue-query";
import { computed, toValue, type MaybeRefOrGetter } from "vue";
import { useAuthSessionStore } from "@/stores/auth-session";
import { toCardItems, toDetailItem, toMyPostItems } from "./api-adapters";
import {
  fetchDiscoverFeed,
  fetchHotTags,
  fetchMyPosts,
  fetchPostDetail,
  fetchSearch,
} from "./mock-posts";
import { isMockFeedEnabled } from "./mock-switch";
import type { PostCardItem, PostDetailItem, PostSortKey } from "./models";
import type { PostSearchCriteria } from "./search-criteria";

/** 作品不存在或无权查看的业务码（契约 30001）。 */
const POST_NOT_FOUND_CODE = 30001;
const DEFAULT_PAGE_SIZE = 24;

interface FeedPage<T> {
  items: T[];
  hasMore: boolean;
  total: number;
}

/** 层级 Query Key 工厂：写操作按层级失效即可联动刷新列表与详情。 */
export const feedKeys = {
  all: ["feed"] as const,
  lists: () => [...feedKeys.all, "list"] as const,
  details: () => [...feedKeys.all, "detail"] as const,
  detail: (postId: string) => [...feedKeys.details(), postId] as const,
  mine: () => [...feedKeys.all, "mine"] as const,
  searches: () => [...feedKeys.all, "search"] as const,
  search: (criteria: PostSearchCriteria) => [...feedKeys.all, "search", criteria] as const,
};

/** 动态排序会让同一作品出现在不同页，按 postId 保留第一次出现的位置。 */
export function flattenPostPages<T extends { postId: string }>(
  pages: readonly { items: T[] }[],
): T[] {
  const seen = new Set<string>();
  const items: T[] = [];
  for (const page of pages) {
    for (const item of page.items) {
      if (seen.has(item.postId)) continue;
      seen.add(item.postId);
      items.push(item);
    }
  }
  return items;
}

/** 发现流。演示开关开启时用本地演示数据，否则走真实接口。 */
export function useDiscoverQuery(sort: MaybeRefOrGetter<PostSortKey> = "LATEST") {
  return useInfiniteQuery({
    queryKey: computed(() => [...feedKeys.lists(), "infinite", { sort: toValue(sort) }] as const),
    initialPageParam: 1,
    queryFn: async ({ pageParam }): Promise<FeedPage<PostCardItem>> => {
      const current = toValue(sort);
      if (isMockFeedEnabled()) {
        const items = await fetchDiscoverFeed(current);
        return { items, total: items.length, hasMore: false };
      }
      const page = await listFeed({ page: pageParam, pageSize: DEFAULT_PAGE_SIZE, sort: current });
      return { items: toCardItems(page.items), total: page.total, hasMore: page.hasMore };
    },
    getNextPageParam: (lastPage, allPages) => (lastPage.hasMore ? allPages.length + 1 : undefined),
  });
}

/** 关注流：只出已关注作者的作品，游客不发起受限请求。 */
export function useFollowingFeedQuery() {
  const authSession = useAuthSessionStore();

  return useInfiniteQuery({
    queryKey: [...feedKeys.lists(), "following", "infinite"] as const,
    initialPageParam: 1,
    queryFn: async ({ pageParam, signal }): Promise<FeedPage<PostCardItem>> => {
      if (isMockFeedEnabled()) {
        const items = await fetchDiscoverFeed("LATEST");
        return { items, total: items.length, hasMore: false };
      }
      const page = await listFollowingFeed(
        { page: pageParam, pageSize: DEFAULT_PAGE_SIZE },
        { signal },
      );
      return { items: toCardItems(page.items), total: page.total, hasMore: page.hasMore };
    },
    getNextPageParam: (lastPage, allPages) => (lastPage.hasMore ? allPages.length + 1 : undefined),
    enabled: computed(() => Boolean(authSession.token)),
    meta: { requiresAuth: true },
  });
}

/**
 * 后端对「不存在」与「无权查看」统一返回 404 / 30001，这里把它转成 `null`，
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
  const authSession = useAuthSessionStore();

  return useInfiniteQuery({
    queryKey: feedKeys.mine(),
    initialPageParam: 1,
    queryFn: async ({ pageParam, signal }) => {
      if (isMockFeedEnabled()) {
        const items = await fetchMyPosts();
        return { items, total: items.length, hasMore: false };
      }
      const page = await listMine({ page: pageParam, pageSize: DEFAULT_PAGE_SIZE }, { signal });
      return { items: toMyPostItems(page.items), total: page.total, hasMore: page.hasMore };
    },
    getNextPageParam: (lastPage, allPages) => (lastPage.hasMore ? allPages.length + 1 : undefined),
    enabled: computed(() => Boolean(authSession.token)),
    meta: { requiresAuth: true },
  });
}

/** 某个作者的作品（个人主页作品区）。 */
export function useAuthorPostsQuery(authorId: MaybeRefOrGetter<string>) {
  return useInfiniteQuery({
    queryKey: computed(
      () => [...feedKeys.lists(), { authorId: toValue(authorId), sort: "LATEST" }] as const,
    ),
    initialPageParam: 1,
    queryFn: async ({ pageParam }): Promise<FeedPage<PostCardItem>> => {
      if (isMockFeedEnabled()) {
        const items = await fetchDiscoverFeed("LATEST");
        return { items, total: items.length, hasMore: false };
      }
      const page = await listFeed({
        authorId: toValue(authorId),
        page: pageParam,
        pageSize: DEFAULT_PAGE_SIZE,
      });
      return { items: toCardItems(page.items), total: page.total, hasMore: page.hasMore };
    },
    getNextPageParam: (lastPage, allPages) => (lastPage.hasMore ? allPages.length + 1 : undefined),
    enabled: computed(() => Boolean(toValue(authorId))),
  });
}

/** 公开热门标签：搜索页筛选与发布页快捷点选用。 */
export function useHotTagsQuery(limit = 30) {
  return useQuery<{ tagId: string; name: string; postCount: number }[]>({
    queryKey: [...feedKeys.all, "hot-tags", limit] as const,
    staleTime: 5 * 60 * 1000,
    queryFn: async () => {
      if (isMockFeedEnabled()) {
        return fetchHotTags(limit);
      }
      const tags = await listHotTags({ limit });
      return tags.map((tag) => ({ tagId: tag.tagId, name: tag.name, postCount: tag.postCount }));
    },
  });
}

/** 多维检索。 */
export function useSearchQuery(
  criteria: MaybeRefOrGetter<PostSearchCriteria>,
  enabled: MaybeRefOrGetter<boolean>,
) {
  return useInfiniteQuery({
    queryKey: computed(() => feedKeys.search(toValue(criteria))),
    initialPageParam: 1,
    queryFn: async ({ pageParam }): Promise<FeedPage<PostCardItem>> => {
      const current = toValue(criteria);
      if (isMockFeedEnabled()) {
        const items = await fetchSearch(current);
        return { items, total: items.length, hasMore: false };
      }
      const page = await search({
        keyword: current.keyword,
        tagIds: current.tagIds,
        from: current.from,
        to: current.to,
        contentType: current.contentType,
        sort: current.sort,
        page: pageParam,
        pageSize: DEFAULT_PAGE_SIZE,
      });
      return { items: toCardItems(page.items), total: page.total, hasMore: page.hasMore };
    },
    getNextPageParam: (lastPage, allPages) => (lastPage.hasMore ? allPages.length + 1 : undefined),
    enabled: computed(() => toValue(enabled)),
  });
}
