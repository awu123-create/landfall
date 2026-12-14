import { isApiError } from "@landfall/shared";

export const AI_ERROR_CODES = {
  RATE_LIMIT: 60001,
  UNAVAILABLE: 60002,
} as const;

export interface AiErrorNotice {
  kind: "quota" | "unavailable" | "error";
  message: string;
}

/**
 * 将 AI 接口异常翻译为对用户友好的降级提示（不阻断手工创作或详情阅读）。
 */
export function describeAiError(error: unknown): AiErrorNotice {
  if (isApiError(error)) {
    if (error.httpStatus === 429 || error.code === AI_ERROR_CODES.RATE_LIMIT) {
      return {
        kind: "quota",
        message: error.message || "今日 AI 配额已用完，明日 0 点重置；您仍可正常编辑发布与阅读。",
      };
    }
    if (error.httpStatus === 503 || error.code === AI_ERROR_CODES.UNAVAILABLE) {
      return {
        kind: "unavailable",
        message: error.message || "AI 服务暂不可用或未配置，不影响正常使用社区功能。",
      };
    }
    return {
      kind: "error",
      message: error.message || "AI 请求失败，请稍后重试。",
    };
  }
  return {
    kind: "error",
    message: error instanceof Error ? error.message : "AI 请求失败，请稍后重试。",
  };
}

/** 解析当前输入框标签并规范化去重。 */
export function normalizeTagNames(tags: string[]): string[] {
  return Array.from(new Set(tags.map((tag) => tag.trim().replace(/^#+/, "")).filter(Boolean)));
}

/** 合并采纳 AI 推荐标签，保留已有顺序且不超过上限。 */
export function mergeAdoptedTags(
  existingTags: string[],
  incomingTags: string[],
  maxTags = 10,
): string[] {
  const merged = normalizeTagNames(existingTags);
  for (const raw of incomingTags) {
    const tag = raw.trim().replace(/^#+/, "");
    if (!tag || merged.includes(tag)) {
      continue;
    }
    if (merged.length >= maxTags) {
      break;
    }
    merged.push(tag);
  }
  return merged;
}

/** 将 AI 摘要追加到正文末尾。 */
export function appendSummaryToContent(content: string, summary: string): string {
  const trimmedSummary = summary.trim();
  if (!trimmedSummary) {
    return content;
  }
  const trimmedContent = content.trimEnd();
  if (!trimmedContent) {
    return trimmedSummary;
  }
  return `${trimmedContent}\n\n> AI 摘要：${trimmedSummary}`;
}
