import { isApiError } from "@landfall/shared";

export interface AiErrorNotice {
  kind: "warning" | "error";
  message: string;
}

const MAX_POST_TAGS = 10;

export function normalizeTagName(raw: string): string {
  return raw.trim().replace(/^#+/, "").trim().toLowerCase();
}

export function normalizeTagNames(tags: readonly string[]): string[] {
  const seen = new Set<string>();
  const normalized: string[] = [];
  for (const tag of tags) {
    const cleaned = normalizeTagName(tag);
    if (!cleaned || seen.has(cleaned)) {
      continue;
    }
    seen.add(cleaned);
    normalized.push(cleaned);
  }
  return normalized;
}

export function mergeAdoptedTags(
  currentTags: readonly string[],
  incomingTags: readonly string[],
  maxTags = MAX_POST_TAGS,
): string[] {
  const merged = normalizeTagNames(currentTags);
  const seen = new Set(merged);
  for (const tag of incomingTags) {
    if (merged.length >= maxTags) {
      break;
    }
    const cleaned = normalizeTagName(tag);
    if (!cleaned || seen.has(cleaned)) {
      continue;
    }
    seen.add(cleaned);
    merged.push(cleaned);
  }
  return merged;
}

export function appendSummaryToContent(currentContent: string, summary: string): string {
  const cleanedSummary = summary.trim();
  if (!cleanedSummary) {
    return currentContent;
  }
  const trimmedCurrent = currentContent.trimEnd();
  if (!trimmedCurrent) {
    return cleanedSummary;
  }
  return `${trimmedCurrent}\n\n摘要：${cleanedSummary}`;
}

export function describeAiError(error: unknown): AiErrorNotice {
  if (isApiError(error)) {
    if (error.code === 60001 || error.httpStatus === 429) {
      return {
        kind: "warning",
        message: error.message || "今日 AI 助手调用次数已达上限，明天再来试试吧。",
      };
    }
    if (error.code === 60002 || error.httpStatus === 503) {
      return {
        kind: "warning",
        message: error.message || "AI 服务暂不可用，请稍后再试，不影响正常发布与浏览。",
      };
    }
    if (error.code === 30001 || error.httpStatus === 404) {
      return {
        kind: "error",
        message: "作品不存在或当前账号无权查看，无法生成 AI 总结。",
      };
    }
    if (error.code === 10400 || error.httpStatus === 400) {
      return {
        kind: "error",
        message: error.message || "请至少填写标题或正文后再使用 AI 创作助手。",
      };
    }
    return {
      kind: "error",
      message: error.message || "AI 请求失败，请稍后重试。",
    };
  }
  if (error instanceof Error && error.message.trim()) {
    return { kind: "error", message: error.message };
  }
  return { kind: "error", message: "AI 请求失败，请检查网络后重试。" };
}
