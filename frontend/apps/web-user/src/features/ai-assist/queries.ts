import { publishAssist, summarizePost, type AiPublishAssistReq } from "@landfall/shared";
import { useMutation } from "@tanstack/vue-query";
import { toValue, type MaybeRefOrGetter } from "vue";

/** 发布页 AI 创作助手调用（按需触发，不落库）。 */
export function usePublishAssistMutation() {
  return useMutation({
    mutationFn: (req: AiPublishAssistReq) => publishAssist(req),
  });
}

/** 作品详情页 AI 正文 + 可见评论双总结调用（仅用户主动触发）。 */
export function usePostSummaryMutation(postId: MaybeRefOrGetter<string>) {
  return useMutation({
    mutationFn: () => summarizePost(toValue(postId)),
  });
}
