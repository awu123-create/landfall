import type { PostResp } from "@landfall/shared";
import {
  getCreatePostMockHandler,
  getListHotTagsMockHandler,
  getPublishAssistMockHandler,
  useMockHandlers,
} from "@landfall/shared/mocks";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { cleanup, fireEvent, render, waitFor } from "@testing-library/vue";
import { createPinia } from "pinia";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { createMemoryHistory, createRouter } from "vue-router";
import { USER_TOKEN_STORAGE_KEY } from "@/stores/auth-session";
import PostEditorForm from "../PostEditorForm.vue";

const { createPostMock, publishAssistMock } = vi.hoisted(() => ({
  createPostMock: vi.fn(),
  publishAssistMock: vi.fn(),
}));

const INITIAL_TEN_TAGS = Array.from({ length: 10 }, (_, index) => `标签${index + 1}`).join(", ");

async function renderForm(initialTagNames?: string[]) {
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
  const rendered = render(PostEditorForm, {
    props: {
      mode: "create",
      initial: {
        postId: "",
        title: "",
        content: "",
        visibility: "PUBLIC" as const,
        tagNames: initialTagNames ?? [],
        media: [],
      },
    },
    global: { plugins: [pinia, router, [VueQueryPlugin, { queryClient }] as never] },
  });
  return { ...rendered, router };
}

async function fillRequiredFields(
  utils: Awaited<ReturnType<typeof renderForm>>,
  tags: string,
): Promise<void> {
  await fireEvent.update(utils.getByLabelText("标题"), "测试标题");
  await fireEvent.update(utils.getByLabelText("正文"), "测试正文");
  await fireEvent.update(utils.getByLabelText("标签（可选，用逗号分隔）"), tags);
}

describe("PostEditorForm tags", () => {
  beforeEach(() => {
    window.localStorage.clear();
    createPostMock.mockReset();
    publishAssistMock.mockReset();
    createPostMock.mockResolvedValue(undefined);
    useMockHandlers(
      getListHotTagsMockHandler([]),
      getCreatePostMockHandler(async ({ request }) => {
        createPostMock(await request.json());
        return { postId: "created-post" } as PostResp;
      }),
      getPublishAssistMockHandler(async ({ request }) => publishAssistMock(await request.json())),
    );
  });

  afterEach(() => {
    cleanup();
    window.localStorage.clear();
  });

  it("按逗号与换行切分，保留内部空格并按大小写不敏感去重", async () => {
    const utils = await renderForm();
    await fillRequiredFields(utils, "#Spring Boot，Vue 3,spring boot, #VUE 3");

    await fireEvent.click(utils.getByRole("button", { name: /^发布$/ }));

    await waitFor(() =>
      expect(createPostMock).toHaveBeenCalledWith(
        expect.objectContaining({ tagNames: ["Spring Boot", "Vue 3"] }),
      ),
    );
  });

  it("第 11 个标签立即显示错误、禁用提交且不发送创建请求", async () => {
    const utils = await renderForm();
    await fillRequiredFields(utils, `${INITIAL_TEN_TAGS}, 标签11`);

    expect(await utils.findByText("最多 10 个标签")).toBeTruthy();
    const submit = utils.getByRole("button", { name: /^发布$/ });
    expect((submit as HTMLButtonElement).disabled).toBe(true);
    await fireEvent.click(submit);
    expect(createPostMock).not.toHaveBeenCalled();
  });

  it("单标签超过 50 字立即显示错误并禁用提交", async () => {
    const utils = await renderForm();
    await fillRequiredFields(utils, "长".repeat(51));

    expect(await utils.findByText("单个标签不能超过 50 字")).toBeTruthy();
    const submit = utils.getByRole("button", { name: /^发布$/ }) as HTMLButtonElement;
    expect(submit.disabled).toBe(true);
    await fireEvent.click(submit);
    expect(createPostMock).not.toHaveBeenCalled();
  });

  it("热门点选、AI 单个采用与全部采用都不静默丢弃标签", async () => {
    window.localStorage.setItem(USER_TOKEN_STORAGE_KEY, "tok-editor");
    useMockHandlers(
      getListHotTagsMockHandler([
        { tagId: "00000000-0000-4000-8000-000000000001", name: "热门十一", postCount: 1 },
      ]),
    );
    publishAssistMock.mockResolvedValue({
      suggestedTags: ["AI 十一", "AI 十二"],
      polishedContent: "润色正文",
      summary: "摘要",
    });
    const utils = await renderForm(INITIAL_TEN_TAGS.split(", "));
    const tagInput = utils.getByLabelText("标签（可选，用逗号分隔）") as HTMLInputElement;
    await fireEvent.update(utils.getByLabelText("标题"), "测试标题");
    await fireEvent.update(utils.getByLabelText("正文"), "测试正文");

    await fireEvent.click(await utils.findByRole("button", { name: "添加标签 热门十一" }));
    expect(tagInput.value).toContain("热门十一");

    await fireEvent.click(utils.getByRole("button", { name: "生成 AI 建议" }));
    await fireEvent.click(await utils.findByRole("button", { name: "+ #AI 十一" }));
    expect(tagInput.value).toContain("AI 十一");

    await fireEvent.click(utils.getByRole("button", { name: "全部采用" }));
    expect(tagInput.value).toContain("AI 十二");
  });
});
