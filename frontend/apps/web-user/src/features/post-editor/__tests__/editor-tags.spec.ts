import type { CreatePostReq } from "@landfall/shared";
import { getCreatePostMockHandler, useMockHandlers } from "@landfall/shared/mocks";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { cleanup, fireEvent, render, waitFor } from "@testing-library/vue";
import { createPinia } from "pinia";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { createMemoryHistory, createRouter } from "vue-router";
import PostEditorForm from "../PostEditorForm.vue";

const { createPostMock } = vi.hoisted(() => ({ createPostMock: vi.fn() }));

vi.mock("@/features/feed", async (importOriginal) => {
  const actual = await importOriginal<typeof import("@/features/feed")>();
  return { ...actual, useHotTagsQuery: () => ({ data: { value: [] } }) };
});

vi.mock("@/features/media", async (importOriginal) => {
  const actual = await importOriginal<typeof import("@/features/media")>();
  return {
    ...actual,
    useUploadLimitsQuery: () => ({ data: { value: undefined } }),
    MediaUploader: { name: "MediaUploader", template: '<div data-testid="media-uploader" />' },
  };
});

async function renderForm() {
  const pinia = createPinia();
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false }, mutations: { retry: false } },
  });
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: "/", name: "publish", component: { template: "<div />" } },
      { path: "/posts/:postId", name: "post-detail", component: { template: "<div />" } },
    ],
  });
  await router.push("/");
  await router.isReady();
  return render(PostEditorForm, {
    props: { mode: "create" as const },
    global: { plugins: [pinia, router, [VueQueryPlugin, { queryClient }] as never] },
  });
}

beforeEach(() => {
  createPostMock.mockReset();
  createPostMock.mockResolvedValue({ postId: "post-new" });
  useMockHandlers(
    getCreatePostMockHandler(async ({ request }) => createPostMock(await request.json())),
  );
});

afterEach(() => {
  cleanup();
});

describe("PostEditorForm 标签切分与校验", () => {
  it("只按逗号与换行切分，保留标签内部空格并按大小写不敏感去重", async () => {
    const { getByLabelText, getByRole } = await renderForm();

    await fireEvent.update(getByLabelText("标题"), "周末的海边");
    await fireEvent.update(getByLabelText("正文"), "正文内容");
    await fireEvent.update(
      getByLabelText(/标签/),
      "Spring Boot, Vue 3, java, Java，旅行记录, 旅行记录",
    );
    await fireEvent.click(getByRole("button", { name: "发布" }));

    await waitFor(() => expect(createPostMock).toHaveBeenCalledTimes(1));
    const payload = createPostMock.mock.calls[0]?.[0] as CreatePostReq | undefined;
    expect(payload?.tagNames).toEqual(["Spring Boot", "Vue 3", "java", "旅行记录"]);
  });

  it("第 11 个标签直接报错并禁用提交，不再静默截断", async () => {
    const { findByText, getByLabelText, getByRole } = await renderForm();
    const eleven = Array.from({ length: 11 }, (_, index) => `标签${index + 1}`).join(",");

    await fireEvent.update(getByLabelText(/标签/), eleven);

    expect(await findByText("最多 10 个标签")).toBeTruthy();
    expect(getByRole("button", { name: "发布" })).toHaveProperty("disabled", true);
    expect(createPostMock).not.toHaveBeenCalled();
  });

  it("单个标签超过 50 字时同样报错并禁用提交", async () => {
    const { findByText, getByLabelText, getByRole } = await renderForm();

    await fireEvent.update(getByLabelText(/标签/), "超".repeat(51));

    expect(await findByText("单个标签不能超过 50 字")).toBeTruthy();
    expect(getByRole("button", { name: "发布" })).toHaveProperty("disabled", true);
  });
});
