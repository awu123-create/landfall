import {
  getAiQuota,
  publishAssist,
  summarizePost,
  type AiPublishAssistReq,
  type AiQuotaResp,
} from "@landfall/shared";
import { useMutation, useQuery, useQueryClient } from "@tanstack/vue-query";
import { toValue, type MaybeRefOrGetter } from "vue";

export const aiKeys = {
  all: ["ai"] as const,
  quota: () => [...aiKeys.all, "quota"] as const,
  summary: (postId: string) => [...aiKeys.all, "summary", postId] as const,
};

/** 查询当前登录用户今日 AI 剩余配额（仅在已登录且启用时拉取）。 */
export function useAiQuotaQuery(enabled: MaybeRefOrGetter<boolean> = true) {
  return useQuery({
    queryKey: aiKeys.quota(),
    queryFn: ({ signal }) => getAiQuota({ signal }),
    enabled: () => toValue(enabled),
    retry: false,
    staleTime: 60_000,
  });
}

/** 发布页 AI 创作助手调用（推荐标签 / 润色 / 摘要）。 */
export function usePublishAssistMutation() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (req: AiPublishAssistReq) => publishAssist(req),
    onSuccess: (data) => {
      queryClient.setQueryData<AiQuotaResp | undefined>(aiKeys.quota(), (prev) =>
        prev ? { ...prev, remaining: data.remainingDailyQuota } : prev,
      );
      void queryClient.invalidateQueries({ queryKey: aiKeys.quota() });
    },
  });
}

/** 作品详情页 AI 正文 + 公开评论双总结调用（仅用户主动触发）。 */
export function usePostSummaryMutation(postId: MaybeRefOrGetter<string>) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: () => summarizePost(toValue(postId)),
    onSuccess: (data) => {
      queryClient.setQueryData<AiQuotaResp | undefined>(aiKeys.quota(), (prev) =>
        prev ? { ...prev, remaining: data.remainingDailyQuota } : prev,
      );
      void queryClient.invalidateQueries({ queryKey: aiKeys.quota() });
    },
  });
}
