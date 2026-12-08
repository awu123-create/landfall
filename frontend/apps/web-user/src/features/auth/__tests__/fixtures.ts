import type { AuthUserResp } from "@landfall/shared";

export function createAuthUser(overrides: Partial<AuthUserResp> = {}): AuthUserResp {
  return {
    userId: "019ac0d6-d400-7000-8000-000000000010",
    username: "asuka_dev",
    email: "asuka@landfall.local",
    nickname: "见屿创作者",
    bio: "",
    status: "NORMAL",
    roles: ["ROLE_USER"],
    permissions: [],
    ...overrides,
  };
}
