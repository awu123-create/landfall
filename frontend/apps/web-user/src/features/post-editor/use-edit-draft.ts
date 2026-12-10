import { getEditDraft, type CreatePostReqVisibility, type PostEditResp } from "@landfall/shared";
import { useQuery } from "@tanstack/vue-query";
import { computed, toValue, type MaybeRefOrGetter } from "vue";
import type { MediaAssetKind, MediaPlayMode, PlayableMedia } from "@/features/media";

export const postEditorKeys = {
  all: ["post-editor"] as const,
  draft: (postId: string) => [...postEditorKeys.all, "draft", postId] as const,
};

/** 编辑页的初始值；`media` 供九宫格回显缩略图与顺序。 */
export interface EditorInitialValues {
  postId: string;
  title: string;
  content: string;
  visibility: CreatePostReqVisibility;
  tagNames: string[];
  media: PlayableMedia[];
}

function toKind(raw: string): MediaAssetKind {
  return raw === "VIDEO" ? "VIDEO" : "IMAGE";
}

function toPlayMode(raw: string): MediaPlayMode {
  return raw === "HLS" || raw === "RANGE" ? raw : "IMAGE";
}

function toInitial(draft: PostEditResp): EditorInitialValues {
  return {
    postId: draft.postId,
    title: draft.title,
    content: draft.content,
    visibility: draft.visibility,
    tagNames: draft.tagNames,
    media: draft.media.map((item) => ({
      assetId: item.assetId,
      mediaType: toKind(item.mediaType),
      rawUrl: item.rawUrl,
      coverUrl: item.coverUrl ?? null,
      hlsUrl: item.hlsUrl ?? null,
      playMode: toPlayMode(item.playMode),
    })),
  };
}

/** 读取编辑草稿；非作者或已删除的作品返回 30001，由页面壳呈现「无权编辑」。 */
export function useEditDraftQuery(postId: MaybeRefOrGetter<string>) {
  return useQuery({
    queryKey: computed(() => postEditorKeys.draft(toValue(postId))),
    queryFn: async () => toInitial(await getEditDraft(toValue(postId))),
    enabled: computed(() => Boolean(toValue(postId))),
    retry: false,
  });
}
