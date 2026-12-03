import { useQuery } from "@tanstack/vue-query";
import { computed, toValue, type MaybeRefOrGetter } from "vue";
import { fetchDiscoverFeed, fetchMyPosts, fetchPostDetail, fetchSearch } from "./mock-posts";
import type { MyPostItem, PostCardItem, PostDetailItem } from "./models";
import type { PostSearchCriteria } from "./search-criteria";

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
};

/** 发现流。TODO(#24)：把 `fetchDiscoverFeed` 换成生成的 `listPosts` 请求函数并接上分页参数。 */
export function useDiscoverQuery() {
  return useQuery<PostCardItem[]>({
    queryKey: feedKeys.list({ sort: "LATEST" }),
    queryFn: () => fetchDiscoverFeed(),
  });
}

/** 作品详情。TODO(#24)：换成生成的 `getPost` 请求函数。 */
export function usePostDetailQuery(postId: MaybeRefOrGetter<string>) {
  return useQuery<PostDetailItem | null>({
    queryKey: computed(() => feedKeys.detail(toValue(postId))),
    queryFn: () => fetchPostDetail(toValue(postId)),
    enabled: computed(() => Boolean(toValue(postId))),
  });
}

/** 我的作品（含私密与被下架）。TODO(#24)：换成生成的 `listMyPosts` 请求函数。 */
export function useMyPostsQuery() {
  return useQuery<MyPostItem[]>({
    queryKey: feedKeys.mine(),
    queryFn: () => fetchMyPosts(),
  });
}

/** 多维检索。TODO(#25)：换成生成的 `search` 请求函数，参数结构已与契约一致。 */
export function useSearchQuery(
  criteria: MaybeRefOrGetter<PostSearchCriteria>,
  enabled: MaybeRefOrGetter<boolean>,
) {
  return useQuery<PostCardItem[]>({
    queryKey: computed(() => [...feedKeys.all, "search", toValue(criteria)] as const),
    queryFn: () => fetchSearch(toValue(criteria)),
    enabled: computed(() => toValue(enabled)),
  });
}
