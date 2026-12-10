import { deleteTag, listTags, renameTag, type ListTagsParams } from "@landfall/shared";
import { type QueryClient, useMutation, useQuery, useQueryClient } from "@tanstack/vue-query";
import { computed, toValue, type MaybeRefOrGetter } from "vue";

export const adminTagKeys = {
  all: ["admin", "tags"] as const,
  list: (params: ListTagsParams) => [...adminTagKeys.all, "list", params] as const,
};

function invalidateTags(queryClient: QueryClient): void {
  void queryClient.invalidateQueries({ queryKey: adminTagKeys.all });
}

export function useAdminTagsQuery(params: MaybeRefOrGetter<ListTagsParams>) {
  return useQuery({
    queryKey: computed(() => adminTagKeys.list(toValue(params))),
    queryFn: () => listTags(toValue(params)),
    placeholderData: (previous) => previous,
  });
}

export function useRenameTagMutation() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (input: { tagId: string; name: string }) =>
      renameTag(input.tagId, { name: input.name }),
    onSuccess: () => invalidateTags(queryClient),
  });
}

export function useDeleteAdminTagMutation() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (tagId: string) => deleteTag(tagId),
    onSuccess: () => invalidateTags(queryClient),
  });
}
