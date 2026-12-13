import { getEditDraft, type CreatePostReqVisibility, type PostEditResp } from "@landfall/shared";
import { useQuery } from "@tanstack/vue-query";
import { computed, toValue, type MaybeRefOrGetter } from "vue";
import type { MediaAssetKind, MediaPlayMode, PlayableMedia } from "@/features/media";
import { useAuthSessionStore } from "@/stores/auth-session";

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
  if (raw === "IMAGE" || raw === "VIDEO") return raw;
  throw new Error(`未知媒体类型：${raw}`);
}

function toPlayMode(raw: string): MediaPlayMode {
  if (raw === "IMAGE" || raw === "HLS" || raw === "RANGE") return raw;
  throw new Error(`未知媒体播放模式：${raw}`);
}

function toVisibility(raw: string): CreatePostReqVisibility {
  if (raw === "PUBLIC" || raw === "FRIENDS" || raw === "PRIVATE") return raw;
  throw new Error(`未知作品可见范围：${raw}`);
}

function toInitial(draft: PostEditResp): EditorInitialValues {
  return {
    postId: draft.postId,
    title: draft.title,
    content: draft.content,
    visibility: toVisibility(draft.visibility),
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
  const authSession = useAuthSessionStore();

  return useQuery({
    queryKey: computed(() => postEditorKeys.draft(toValue(postId))),
    queryFn: async ({ signal }) => toInitial(await getEditDraft(toValue(postId), { signal })),
    enabled: computed(() => Boolean(authSession.token) && Boolean(toValue(postId))),
    meta: { requiresAuth: true },
    retry: false,
  });
}
