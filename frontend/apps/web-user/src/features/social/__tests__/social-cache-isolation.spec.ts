import { ApiError } from "@landfall/shared";
import {
  getFollowMockHandler,
  getInteractionStateMockHandler,
  getListCommentsMockHandler,
  getListFollowingFeedMockHandler,
  getLogoutMockHandler,
  getMeMockHandler,
  getProfileMockHandler,
  getUnfollowMockHandler,
  useMockHandlers,
} from "@landfall/shared/mocks";
import type {
  AuthUserResp,
  PostInteractionStateResp,
  PostSummaryResp,
  UserProfileResp,
} from "@landfall/shared";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { cleanup, fireEvent, render, waitFor } from "@testing-library/vue";
import { createPinia } from "pinia";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { defineComponent } from "vue";
import { AuthAccountMenu, AuthDialog, handleUnauthorizedAuthError } from "@/features/auth";
import { feedKeys, useFollowingFeedQuery } from "@/features/feed";
import {
  interactionKeys,
  useCommentsQuery,
  useInteractionStateQuery,
} from "@/features/interaction";
import { USER_TOKEN_STORAGE_KEY, useAuthSessionStore } from "@/stores/auth-session";
import { FollowButton } from "../index";
import { socialKeys, useProfileQuery } from "../queries";

const {
  meMock,
  logoutMock,
  profileMock,
  listFollowingFeedMock,
  listCommentsMock,
  interactionStateMock,
  followMock,
  unfollowMock,
} = vi.hoisted(() => ({
  meMock: vi.fn(),
  logoutMock: vi.fn(),
  profileMock: vi.fn(),
  listFollowingFeedMock: vi.fn(),
  listCommentsMock: vi.fn(),
  interactionStateMock: vi.fn(),
  followMock: vi.fn(),
  unfollowMock: vi.fn(),
}));

const FRIENDS_POST_ID = "post-friends-1";
const FOLLOWING_KEY = [...feedKeys.lists(), "following", "infinite"] as const;
const PROFILE_KEY = socialKeys.profile("author-1");
const COMMENTS_KEY = interactionKeys.rootComments(FRIENDS_POST_ID);
const STATE_KEY = interactionKeys.state(FRIENDS_POST_ID);
const SEARCH_KEY = feedKeys.search({ keyword: "露营" });
const COLLECTION_KEY = interactionKeys.collections();

function createAuthUser(overrides: Partial<AuthUserResp> = {}): AuthUserResp {
  return {
    userId: "019ac0d6-d400-7000-8000-000000000010",
    username: "account_a",
    email: "account_a@landfall.local",
    nickname: "甲账号",
    bio: "",
    status: "NORMAL",
    roles: ["ROLE_USER"],
    permissions: [],
    ...overrides,
  };
}

function createProfile(overrides: Partial<UserProfileResp> = {}): UserProfileResp {
  return {
    userId: "author-1",
    nickname: "作者",
    bio: "",
    followerCount: 2,
    followingCount: 2,
    following: true,
    mutualFollow: true,
    self: false,
    ...overrides,
  };
}

function createFriendPost(): PostSummaryResp {
  return {
    postId: FRIENDS_POST_ID,
    title: "仅好友可见的露营清单",
    contentType: "TEXT",
    createdAt: "2026-12-16T00:00:00Z",
    author: { userId: "author-1", nickname: "作者" },
    tags: [],
    stats: { likeCount: 0, collectCount: 0, commentCount: 0, ratingCount: 0, ratingAvg: 0 },
  };
}

function createInteractionState(): PostInteractionStateResp {
  return { likeCount: 1, collectCount: 1, liked: true, collected: true };
}

/** 首次请求返回带登录态的数据；之后的任何重取都挂起，保证断言时缓存里只剩「已清空」状态。 */
function hangAfterFirstResolution<T>(mock: ReturnType<typeof vi.fn>, firstValue: T): void {
  mock.mockResolvedValueOnce(firstValue);
  mock.mockImplementation(() => new Promise(() => {}));
}

function createQueryClient(): QueryClient {
  return new QueryClient({
    defaultOptions: { queries: { retry: false }, mutations: { retry: false } },
  });
}

function renderCacheHarness(options: { includeAccountMenu?: boolean } = {}) {
  const pinia = createPinia();
  const queryClient = createQueryClient();
  const Harness = defineComponent({
    components: options.includeAccountMenu ? { AuthAccountMenu, AuthDialog } : {},
    setup() {
      useFollowingFeedQuery();
      useProfileQuery("author-1");
      useCommentsQuery(FRIENDS_POST_ID);
      useInteractionStateQuery(FRIENDS_POST_ID);
      return {};
    },
    template: options.includeAccountMenu
      ? "<div><AuthAccountMenu /><AuthDialog /></div>"
      : "<div />",
  });
  const rendered = render(Harness, {
    global: { plugins: [pinia, [VueQueryPlugin, { queryClient }]] },
  });
  return { ...rendered, pinia, queryClient };
}

describe("social viewer-dependent cache isolation", () => {
  beforeEach(() => {
    window.localStorage.clear();
    vi.clearAllMocks();
    useMockHandlers(
      getMeMockHandler(() => meMock()),
      getLogoutMockHandler(() => logoutMock()),
      getProfileMockHandler(({ params }) => profileMock(params.userId)),
      getListFollowingFeedMockHandler(() => listFollowingFeedMock()),
      getListCommentsMockHandler(() => listCommentsMock()),
      getInteractionStateMockHandler(() => interactionStateMock()),
      getFollowMockHandler(({ params }) => followMock(params.userId)),
      getUnfollowMockHandler(({ params }) => unfollowMock(params.userId)),
    );
  });

  afterEach(() => {
    cleanup();
  });

  it("clears following feed, profile, comment and interaction caches when the session is rejected", async () => {
    window.localStorage.setItem(USER_TOKEN_STORAGE_KEY, "tok-account-a");
    hangAfterFirstResolution(profileMock, createProfile());
    hangAfterFirstResolution(listFollowingFeedMock, {
      items: [createFriendPost()],
      page: 1,
      pageSize: 24,
      total: 1,
      hasMore: false,
    });
    hangAfterFirstResolution(listCommentsMock, {
      items: [],
      page: 1,
      pageSize: 20,
      total: 0,
      hasMore: false,
    });
    hangAfterFirstResolution(interactionStateMock, createInteractionState());

    const { pinia, queryClient } = renderCacheHarness();

    await waitFor(() => {
      expect(queryClient.getQueryData(FOLLOWING_KEY)).toBeDefined();
      expect(queryClient.getQueryData(PROFILE_KEY)).toBeDefined();
      expect(queryClient.getQueryData(COMMENTS_KEY)).toBeDefined();
      expect(queryClient.getQueryData(STATE_KEY)).toBeDefined();
    });

    const auth = useAuthSessionStore(pinia);
    handleUnauthorizedAuthError(
      new ApiError({ code: 20001, httpStatus: 401, message: "登录状态已失效，请重新登录" }),
      auth,
      queryClient,
    );

    expect(auth.token).toBeNull();
    expect(auth.isAuthDialogOpen).toBe(true);
    // requiresAuth 的查询直接移除，避免下一账号登录后命中旧的好友可见列表
    expect(queryClient.getQueryState(FOLLOWING_KEY)).toBeUndefined();
    await waitFor(() => {
      expect(queryClient.getQueryData(PROFILE_KEY)).toBeUndefined();
      expect(queryClient.getQueryData(COMMENTS_KEY)).toBeUndefined();
      expect(queryClient.getQueryData(STATE_KEY)).toBeUndefined();
    });
  });

  it("clears friend-visible caches after logging out from the account menu", async () => {
    window.localStorage.setItem(USER_TOKEN_STORAGE_KEY, "tok-account-a");
    meMock.mockResolvedValueOnce(createAuthUser());
    logoutMock.mockResolvedValueOnce(undefined);
    hangAfterFirstResolution(profileMock, createProfile());
    hangAfterFirstResolution(listFollowingFeedMock, {
      items: [createFriendPost()],
      page: 1,
      pageSize: 24,
      total: 1,
      hasMore: false,
    });
    hangAfterFirstResolution(listCommentsMock, {
      items: [],
      page: 1,
      pageSize: 20,
      total: 0,
      hasMore: false,
    });
    hangAfterFirstResolution(interactionStateMock, createInteractionState());

    const { findByRole, findByText, pinia, queryClient } = renderCacheHarness({
      includeAccountMenu: true,
    });
    const auth = useAuthSessionStore(pinia);

    expect(await findByText("甲账号")).toBeTruthy();
    await waitFor(() => {
      expect(queryClient.getQueryData(FOLLOWING_KEY)).toBeDefined();
      expect(queryClient.getQueryData(PROFILE_KEY)).toBeDefined();
    });

    await fireEvent.click(await findByRole("button", { name: "退出登录" }));

    await waitFor(() => expect(logoutMock).toHaveBeenCalledTimes(1));
    await waitFor(() => {
      expect(window.localStorage.getItem(USER_TOKEN_STORAGE_KEY)).toBeNull();
      expect(auth.token).toBeNull();
      expect(queryClient.getQueryData(FOLLOWING_KEY)).toBeUndefined();
    });
    await waitFor(() => {
      expect(queryClient.getQueryData(PROFILE_KEY)).toBeUndefined();
      expect(queryClient.getQueryData(COMMENTS_KEY)).toBeUndefined();
      expect(queryClient.getQueryData(STATE_KEY)).toBeUndefined();
    });
    expect(await findByRole("button", { name: "登录" })).toBeTruthy();
  });

  it("invalidates detail, following, search and collection caches after unfollowing", async () => {
    window.localStorage.setItem(USER_TOKEN_STORAGE_KEY, "tok-account-a");
    followMock.mockResolvedValue({ following: true, mutualFollow: true, followerCount: 2 });
    unfollowMock.mockResolvedValueOnce({ following: false, mutualFollow: false, followerCount: 1 });

    const pinia = createPinia();
    const queryClient = createQueryClient();
    const rendered = render(FollowButton, {
      props: { userId: "author-1", isFollowing: true, isMutualFollow: true, isSelf: false },
      global: { plugins: [pinia, [VueQueryPlugin, { queryClient }]] },
    });

    const detailKey = feedKeys.detail(FRIENDS_POST_ID);
    queryClient.setQueryData(detailKey, { postId: FRIENDS_POST_ID, title: "仅好友可见的露营清单" });
    queryClient.setQueryData(FOLLOWING_KEY, {
      pages: [{ items: [createFriendPost()] }],
      pageParams: [1],
    });
    queryClient.setQueryData(SEARCH_KEY, {
      pages: [{ items: [createFriendPost()] }],
      pageParams: [1],
    });
    queryClient.setQueryData(COLLECTION_KEY, { pages: [{ items: [] }], pageParams: [1] });

    await fireEvent.click(rendered.getByRole("button", { name: "互相关注" }));

    await waitFor(() => expect(unfollowMock).toHaveBeenCalledWith("author-1"));
    await waitFor(() => {
      expect(queryClient.getQueryState(detailKey)?.isInvalidated).toBe(true);
      expect(queryClient.getQueryState(FOLLOWING_KEY)?.isInvalidated).toBe(true);
      expect(queryClient.getQueryState(SEARCH_KEY)?.isInvalidated).toBe(true);
      expect(queryClient.getQueryState(COLLECTION_KEY)?.isInvalidated).toBe(true);
    });
  });
});
