import {
  checkSensitiveText,
  createSensitiveWord,
  deleteSensitiveWord,
  listSensitiveWords,
  updateSensitiveWord,
  type CreateSensitiveWordReq,
  type SensitiveWordCheckReq,
  type UpdateSensitiveWordReq,
} from "@landfall/shared";
import { useMutation, useQuery, useQueryClient } from "@tanstack/vue-query";
import { computed, type Ref } from "vue";
import { toListSensitiveWordsParams, type SensitiveWordFilters } from "./word-helpers";

export const wordKeys = {
  all: ["admin", "sensitive-words"] as const,
  lists: () => [...wordKeys.all, "list"] as const,
  list: (filters: SensitiveWordFilters) => [...wordKeys.lists(), filters] as const,
};

export function useSensitiveWordsQuery(filters: Ref<SensitiveWordFilters>) {
  return useQuery({
    queryKey: computed(() => wordKeys.list(filters.value)),
    queryFn: ({ signal }) =>
      listSensitiveWords(toListSensitiveWordsParams(filters.value), { signal }),
    placeholderData: (previous) => previous,
  });
}

export function useCreateSensitiveWordMutation() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (payload: CreateSensitiveWordReq) => createSensitiveWord(payload),
    onSuccess: async () => {
      await queryClient.invalidateQueries({ queryKey: wordKeys.all });
    },
  });
}

export function useUpdateSensitiveWordMutation() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: ({ wordId, payload }: { wordId: string; payload: UpdateSensitiveWordReq }) =>
      updateSensitiveWord(wordId, payload),
    onSuccess: async () => {
      await queryClient.invalidateQueries({ queryKey: wordKeys.all });
    },
  });
}

export function useDeleteSensitiveWordMutation() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (wordId: string) => deleteSensitiveWord(wordId),
    onSuccess: async () => {
      await queryClient.invalidateQueries({ queryKey: wordKeys.all });
    },
  });
}

export function useCheckSensitiveTextMutation() {
  return useMutation({
    mutationFn: (payload: SensitiveWordCheckReq) => checkSensitiveText(payload),
  });
}
