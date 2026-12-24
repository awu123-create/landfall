import type { AiPostSummaryResp, AiPublishAssistReq, AiPublishAssistResp } from "@landfall/shared";

/** 演示模式（VITE_USE_MOCK_FEED=true）下离线生成 AI 创作助手候选，避免打真实接口。 */
export function mockPublishAssist(req: AiPublishAssistReq): AiPublishAssistResp {
  const title = (req.title ?? "").trim() || "未命名作品";
  const existing = new Set((req.existingTags ?? []).map((tag) => tag.trim().toLowerCase()));
  const suggestedTags = ["旅行记录", "生活方式", "手冲咖啡"].filter(
    (tag) => !existing.has(tag.toLowerCase()),
  );
  const content = (req.content ?? "").trim();
  return {
    suggestedTags,
    polishedContent: content ? `${content}\n\n（演示模式润色）` : "",
    summary: `（演示）${title}：记录当下的一刻。`,
  };
}

/** 演示模式下的作品正文 + 评论双总结。 */
export function mockPostSummary(_postId: string): AiPostSummaryResp {
  return {
    postSummary: "（演示）本文记录了一次出行见闻与当下感受。",
    commentSummary: "（演示）评论区围绕画面与体验展开交流。",
  };
}
