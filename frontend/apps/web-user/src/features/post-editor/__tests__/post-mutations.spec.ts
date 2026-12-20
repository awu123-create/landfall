import type { CreatePostReq } from "@landfall/shared";
import {
  getDeletePostMockHandler,
  getUpdatePostMockHandler,
  useMockHandlers,
} from "@landfall/shared/mocks";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { cleanup, fireEvent, render, waitFor } from "@testing-library/vue";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { defineComponent } from "vue";
import { createMemoryHistory, createRouter } from "vue-router";
import { postEditorKeys, useDeletePostMutation, useSavePostMutation } from "../index";

const { updatePostMock, deletePostMock } = vi.hoisted(() => ({
  updatePostMock: vi.fn(),
  deletePostMock: vi.fn(),
}));

const POST_ID = "post-1";
const req: CreatePostReq = { title: "修改后的标题", content: "修改后的正文" };

const MutationHarness = defineComponent({
  setup() {
    const saveMutation = useSavePostMutation();
    const deleteMutation = useDeletePostMutation();
    return {
      save: () => saveMutation.mutateAsync({ postId: POST_ID, req }),
      remove: () => deleteMutation.mutateAsync(POST_ID),
    };
  },
  template: `
    <button type="button" @click="save">保存编辑</button>
    <button type="button" @click="remove">删除作品</button>
  `,
});

async function renderMutations() {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false }, mutations: { retry: false } },
  });
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: "/", name: "discover", component: { template: "<div />" } },
      { path: "/posts/:postId", name: "post-detail", component: { template: "<div />" } },
    ],
  });
  await router.push("/");
  await router.isReady();
  const rendered = render(MutationHarness, {
    global: { plugins: [router, [VueQueryPlugin, { queryClient }] as never] },
  });
  queryClient.setQueryData(postEditorKeys.draft(POST_ID), { title: "旧草稿" });
  return { ...rendered, queryClient, router };
}

describe("post editor mutations", () => {
  beforeEach(() => {
    updatePostMock.mockReset();
    deletePostMock.mockReset();
    updatePostMock.mockResolvedValue(undefined);
    deletePostMock.mockResolvedValue(undefined);
    useMockHandlers(
      getUpdatePostMockHandler(async ({ params, request }) =>
        updatePostMock(params.postId, await request.json()),
      ),
      getDeletePostMockHandler(({ params }) => deletePostMock(params.postId)),
    );
  });

  afterEach(() => {
    cleanup();
  });

  it("保存编辑成功后移除旧草稿缓存", async () => {
    const { getByRole, queryClient } = await renderMutations();

    await fireEvent.click(getByRole("button", { name: "保存编辑" }));

    await waitFor(() => expect(updatePostMock).toHaveBeenCalledWith(POST_ID, req));
    await waitFor(() =>
      expect(queryClient.getQueryData(postEditorKeys.draft(POST_ID))).toBeUndefined(),
    );
  });

  it("删除作品成功后移除旧草稿缓存", async () => {
    const { getByRole, queryClient } = await renderMutations();

    await fireEvent.click(getByRole("button", { name: "删除作品" }));

    await waitFor(() => expect(deletePostMock).toHaveBeenCalledWith(POST_ID));
    await waitFor(() =>
      expect(queryClient.getQueryData(postEditorKeys.draft(POST_ID))).toBeUndefined(),
    );
  });
});
