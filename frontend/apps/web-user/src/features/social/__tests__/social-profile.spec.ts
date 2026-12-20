import {
  getFollowMockHandler,
  getFollowersMockHandler,
  getFollowingMockHandler,
  getListFeedMockHandler,
  getMeMockHandler,
  getProfileMockHandler,
  getUnfollowMockHandler,
  getUpdateProfileMockHandler,
  mockError,
  useMockHandlers,
} from "@landfall/shared/mocks";
import type { AuthUserResp, PageResultUserSummaryResp, UserProfileResp } from "@landfall/shared";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { cleanup, fireEvent, render, waitFor } from "@testing-library/vue";
import { http } from "msw";
import { createPinia } from "pinia";
import { createMemoryHistory, createRouter } from "vue-router";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { Component } from "vue";
import { feedKeys } from "@/features/feed";
import { USER_TOKEN_STORAGE_KEY, useAuthSessionStore } from "@/stores/auth-session";
import { FollowButton, FollowListPanel, ProfilePanel } from "../index";

const {
  profileMock,
  followersMock,
  followingMock,
  followMock,
  unfollowMock,
  meMock,
  listFeedMock,
  updateProfileMock,
} = vi.hoisted(() => ({
  profileMock: vi.fn(),
  followersMock: vi.fn(),
  followingMock: vi.fn(),
  followMock: vi.fn(),
  unfollowMock: vi.fn(),
  meMock: vi.fn(),
  listFeedMock: vi.fn(),
  updateProfileMock: vi.fn(),
}));

function emptyFeedPage() {
  return { items: [], page: 1, pageSize: 24, total: 0, hasMore: false };
}

function createAuthUser(overrides: Partial<AuthUserResp> = {}): AuthUserResp {
  return {
    userId: "u-1",
    username: "viewer_1",
    email: "viewer@landfall.dev",
    nickname: "当前用户",
    bio: "",
    status: "NORMAL" as AuthUserResp["status"],
    roles: ["ROLE_USER"],
    permissions: [],
    ...overrides,
  };
}

function createProfile(overrides: Partial<UserProfileResp> = {}): UserProfileResp {
  return {
    userId: "u-1",
    nickname: "岛屿旅人",
    bio: "记录生活",
    followerCount: 1,
    followingCount: 0,
    following: false,
    mutualFollow: false,
    self: false,
    ...overrides,
  };
}

function createFollowList(): PageResultUserSummaryResp {
  return {
    items: [
      {
        userId: "019ac0d6-d400-7000-8000-000000000002",
        nickname: "阿岚",
        bio: "摄影与徒步",
        following: false,
        mutualFollow: false,
      },
      {
        userId: "019ac0d6-d400-7000-8000-000000000003",
        nickname: "星野",
        bio: "夜跑爱好者",
        following: true,
        mutualFollow: true,
      },
    ],
    page: 1,
    pageSize: 2,
    total: 3,
    hasMore: true,
  };
}

function createTestRouter() {
  const Stub = { template: "<div />" };
  return createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: "/", component: Stub },
      { path: "/u/:userId", component: Stub },
      { path: "/u/:userId/followers", component: Stub },
      { path: "/posts/:postId", component: Stub },
      { path: "/my-posts", component: Stub },
    ],
  });
}

function renderView(component: Component, props: Record<string, unknown>) {
  const pinia = createPinia();
  const router = createTestRouter();
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false }, mutations: { retry: false } },
  });
  const rendered = render(component, {
    props,
    global: { plugins: [pinia, router, [VueQueryPlugin, { queryClient }]] },
  });
  return { ...rendered, pinia, queryClient, router };
}

describe("social profile and follow interactions", () => {
  beforeEach(() => {
    window.localStorage.clear();
    vi.clearAllMocks();
    vi.stubEnv("VITE_USE_MOCK_FEED", "false");
    listFeedMock.mockResolvedValue(emptyFeedPage());
    profileMock.mockResolvedValue(createProfile());
    useMockHandlers(
      getProfileMockHandler(({ params }) => profileMock(params.userId)),
      getFollowersMockHandler(({ params, request }) =>
        followersMock(params.userId, {
          page: Number(new URL(request.url).searchParams.get("page") ?? 1),
        }),
      ),
      getFollowingMockHandler(({ params, request }) =>
        followingMock(params.userId, {
          page: Number(new URL(request.url).searchParams.get("page") ?? 1),
        }),
      ),
      getFollowMockHandler(({ params }) => followMock(params.userId)),
      getUnfollowMockHandler(({ params }) => unfollowMock(params.userId)),
      getMeMockHandler(() => meMock()),
      getListFeedMockHandler(({ request }) => {
        const searchParams = new URL(request.url).searchParams;
        return listFeedMock({
          authorId: searchParams.get("authorId"),
          page: Number(searchParams.get("page") ?? 1),
          pageSize: Number(searchParams.get("pageSize") ?? 24),
        });
      }),
      getUpdateProfileMockHandler(async ({ request }) => updateProfileMock(await request.json())),
    );
  });

  afterEach(() => {
    cleanup();
  });

  it("opens the auth dialog instead of calling the API when a guest clicks 关注", async () => {
    profileMock.mockResolvedValueOnce(createProfile());

    const { getByRole, pinia } = renderView(ProfilePanel, { userId: "u-1" });
    const followButton = await waitFor(() => getByRole("button", { name: "关注" }));

    await fireEvent.click(followButton);

    const authSession = useAuthSessionStore(pinia);
    expect(authSession.isAuthDialogOpen).toBe(true);
    expect(authSession.authNotice).toBe("登录后即可关注 TA");
    expect(followMock).not.toHaveBeenCalled();
  });

  it("follows the user when logged in and flips the button to 互相关注 without refetching", async () => {
    profileMock.mockResolvedValueOnce(createProfile());
    followMock.mockResolvedValueOnce({ following: true, mutualFollow: true, followerCount: 2 });
    window.localStorage.setItem(USER_TOKEN_STORAGE_KEY, "tok-1");

    const { getByRole, findByRole, pinia, queryClient } = renderView(ProfilePanel, {
      userId: "u-1",
    });
    const followingFeedKey = [...feedKeys.lists(), "following", "infinite"] as const;
    queryClient.setQueryData(followingFeedKey, { pages: [], pageParams: [] });
    expect(useAuthSessionStore(pinia).token).toBe("tok-1");

    const followButton = await waitFor(() => getByRole("button", { name: "关注" }));
    await fireEvent.click(followButton);

    await waitFor(() => {
      expect(followMock).toHaveBeenCalledWith("u-1");
    });

    const mutualButton = await findByRole("button", { name: "互相关注" }, { timeout: 3000 });
    expect(mutualButton).toBeTruthy();
    expect(profileMock).toHaveBeenCalledTimes(1);
    expect(queryClient.getQueryState(followingFeedKey)?.isInvalidated).toBe(true);
  });

  it("unfollows the user and invalidates the following feed cache", async () => {
    unfollowMock.mockResolvedValueOnce({ following: false, mutualFollow: false, followerCount: 0 });
    window.localStorage.setItem(USER_TOKEN_STORAGE_KEY, "tok-1");
    const { getByRole, queryClient } = renderView(FollowButton, {
      userId: "u-2",
      isFollowing: true,
      isMutualFollow: false,
      isSelf: false,
    });
    const followingFeedKey = [...feedKeys.lists(), "following", "infinite"] as const;
    queryClient.setQueryData(followingFeedKey, { pages: [], pageParams: [] });

    await fireEvent.click(getByRole("button", { name: "已关注" }));

    await waitFor(() => expect(unfollowMock).toHaveBeenCalledWith("u-2"));
    await waitFor(() =>
      expect(queryClient.getQueryState(followingFeedKey)?.isInvalidated).toBe(true),
    );
  });

  it("shows a disabled 本人主页 button on the viewer's own profile", async () => {
    profileMock.mockResolvedValueOnce(createProfile({ self: true }));

    const { getByRole } = renderView(ProfilePanel, { userId: "u-1" });
    const selfButton = await waitFor(() => getByRole("button", { name: "本人主页" }));

    expect(selfButton.hasAttribute("disabled")).toBe(true);
  });

  it("renders follower rows and emits the next page when paginating", async () => {
    followersMock.mockResolvedValueOnce(createFollowList());

    const { findByText, getByRole, emitted } = renderView(FollowListPanel, {
      userId: "u-1",
      mode: "followers",
      page: 1,
    });

    expect(await findByText("阿岚")).toBeTruthy();
    expect(await findByText("星野")).toBeTruthy();
    expect(followersMock).toHaveBeenCalledWith("u-1", { page: 1 });

    await fireEvent.click(getByRole("button", { name: "下一页" }));

    expect(emitted().changePage?.[0]).toEqual([2]);
  });

  it("switches between 粉丝 and 关注 lists by emitting the selected mode", async () => {
    followersMock.mockResolvedValueOnce(createFollowList());

    const { getByRole, emitted } = renderView(FollowListPanel, {
      userId: "u-1",
      mode: "followers",
      page: 1,
    });

    await fireEvent.click(getByRole("button", { name: "查看关注列表" }));

    expect(emitted().selectMode?.[0]).toEqual(["following"]);
  });

  it("renders the viewer's own row as a disabled 本人主页 button in the list", async () => {
    window.localStorage.setItem(USER_TOKEN_STORAGE_KEY, "tok-1");
    meMock.mockResolvedValueOnce(createAuthUser({ userId: "u-1" }));
    followersMock.mockResolvedValueOnce({
      items: [
        { userId: "u-1", nickname: "当前用户", bio: "", following: false, mutualFollow: false },
        { userId: "u-2", nickname: "阿岚", bio: "", following: true, mutualFollow: true },
      ],
      page: 1,
      pageSize: 2,
      total: 2,
      hasMore: false,
    });

    const { findAllByRole } = renderView(FollowListPanel, {
      userId: "target-1",
      mode: "followers",
      page: 1,
    });

    const [selfButton] = await findAllByRole("button", { name: "本人主页" });
    expect(selfButton).toBeTruthy();
    expect(selfButton?.hasAttribute("disabled")).toBe(true);

    if (selfButton) {
      await fireEvent.click(selfButton);
    }
    expect(followMock).not.toHaveBeenCalled();
  });

  it("exports FollowButton from the feature index for cross-feature use", async () => {
    const { getByRole } = renderView(FollowButton, {
      userId: "u-1",
      isFollowing: false,
      isMutualFollow: false,
      isSelf: true,
    });

    const selfButton = await waitFor(() => getByRole("button", { name: "本人主页" }));
    expect(selfButton.hasAttribute("disabled")).toBe(true);
  });

  it("renders the author's works and the manage link on the viewer's own profile", async () => {
    profileMock.mockResolvedValueOnce(createProfile({ self: true }));
    listFeedMock.mockResolvedValueOnce({
      items: [
        {
          postId: "p-1",
          title: "海边的一天",
          coverUrl: undefined,
          contentType: "TEXT",
          author: { userId: "u-1", nickname: "岛屿旅人", avatarUrl: undefined },
          tags: [],
          createdAt: "2026-12-03T00:00:00Z",
          stats: {
            likeCount: 0,
            collectCount: 0,
            commentCount: 0,
            ratingCount: 0,
            ratingAvg: 0,
          },
        },
      ],
      page: 1,
      pageSize: 24,
      total: 1,
      hasMore: false,
    });

    const { findByText, getByRole } = renderView(ProfilePanel, { userId: "u-1" });

    expect(await findByText("海边的一天")).toBeTruthy();
    const manageLink = getByRole("link", { name: "管理我的作品" });
    expect(manageLink.getAttribute("href")).toBe("/my-posts");
    expect(listFeedMock).toHaveBeenCalledWith({ authorId: "u-1", page: 1, pageSize: 24 });
  });

  it("shows a retry button when the profile fails and refetches on click", async () => {
    useMockHandlers(
      http.get(
        "*/api/v1/public/users/u-1/profile",
        () => {
          profileMock("u-1");
          return mockError(404, 50002, "该用户不存在或已停用");
        },
        { once: true },
      ),
    );
    profileMock.mockResolvedValueOnce(createProfile());

    const { findByText, getByRole } = renderView(ProfilePanel, { userId: "u-1" });

    expect(await findByText("该用户不存在或已停用")).toBeTruthy();
    await fireEvent.click(getByRole("button", { name: "重新加载" }));

    expect(await findByText("岛屿旅人")).toBeTruthy();
    expect(profileMock).toHaveBeenCalledTimes(2);
  });

  it("opens the profile edit dialog and saves nickname and bio", async () => {
    profileMock.mockResolvedValueOnce(createProfile({ self: true }));
    updateProfileMock.mockResolvedValueOnce(createAuthUser({ nickname: "新昵称" }));

    const { findByRole, getByLabelText, getByRole } = renderView(ProfilePanel, { userId: "u-1" });

    await fireEvent.click(await findByRole("button", { name: "编辑资料" }));
    const nicknameInput = await findByRole("textbox", { name: "昵称" });
    await fireEvent.update(nicknameInput, "新昵称");
    await fireEvent.click(getByRole("button", { name: "保存" }));

    await waitFor(() => {
      expect(updateProfileMock).toHaveBeenCalledWith({ nickname: "新昵称", bio: "记录生活" });
    });
    expect(getByLabelText("个人简介")).toBeTruthy();
  });

  it("shows the sensitive word error when saving a rejected nickname", async () => {
    profileMock.mockResolvedValueOnce(createProfile({ self: true }));
    useMockHandlers(
      http.put("*/api/v1/auth/profile", () => mockError(400, 30004, "内容包含敏感词：测试")),
    );

    const { findByRole, findByText } = renderView(ProfilePanel, { userId: "u-1" });

    await fireEvent.click(await findByRole("button", { name: "编辑资料" }));
    const nicknameInput = await findByRole("textbox", { name: "昵称" });
    await fireEvent.update(nicknameInput, "含敏感词昵称");
    await fireEvent.click(await findByRole("button", { name: "保存" }));

    expect(await findByText(/内容包含敏感词/)).toBeTruthy();
  });
});
