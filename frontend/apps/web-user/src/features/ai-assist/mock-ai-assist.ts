import type { AiPostSummaryResp, AiPublishAssistReq, AiPublishAssistResp } from "@landfall/shared";

/** 离线演示用的确定性总结，不请求后端，也不写入演示作品数据。 */
export function mockSummarizePost(postId: string): AiPostSummaryResp {
  return {
    postSummary: `作品 ${postId} 的演示总结：作者记录了创作过程与最值得保留的细节。`,
    commentSummary: "演示评论观点：读者关注实际体验，并补充了自己的相关经历。",
  };
}

/** 离线演示用的确定性创作建议，输入不变则输出不变。 */
export function mockPublishAssist(req: AiPublishAssistReq): AiPublishAssistResp {
  const title = req.title?.trim() || "未命名作品";
  const content = req.content?.trim() ?? "";
  const existingTags = new Set((req.existingTags ?? []).map((tag) => tag.toLowerCase()));
  const suggestedTags = ["创作记录", "生活灵感"].filter(
    (tag) => !existingTags.has(tag.toLowerCase()),
  );

  return {
    suggestedTags,
    polishedContent: content
      ? `${content}\n\n演示润色：保留原有事实，补充一处具体感受，让表达更顺畅。`
      : `${title}：用一处具体细节展开记录，呈现这次创作的起点与收获。`,
    summary: `${title}：一段关于创作过程与真实体验的演示摘要。`,
  };
}
