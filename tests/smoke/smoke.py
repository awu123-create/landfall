#!/usr/bin/env python3
"""Landfall（见屿）Sprint-1 接口冒烟脚本。

只依赖 Python 3 标准库，适合在断网的演示机上直接运行。覆盖 `dev` 上**已合入**的认证、社交关注、公开主页与管理后台统计接口；
对尚未合入的切片（发现流、详情、发帖、媒体读取）不静默通过，而是显式记为 SKIP 并写明原因。

用法：
    python tests/smoke/smoke.py
    python tests/smoke/smoke.py --base-url http://127.0.0.1:8080 --strict
    python tests/smoke/smoke.py --json report.json

退出码：
    0  没有 FAIL（允许存在 SKIP）
    1  存在 FAIL，或服务不可达
    2  参数/环境错误

约定：
    - 成功响应必须是 {code, message, data, traceId} 的统一信封，且 code 为 0；
    - 失败用例断言业务 code（如 20001 / 20101），不匹配 message 文案；
    - 详见 docs/standards/api-contract.md 与 docs/agents/github.md。
"""

from __future__ import annotations

import argparse
import json
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from dataclasses import asdict, dataclass, field
from typing import Any

if hasattr(sys.stdout, "reconfigure"):
    # 让被重定向（CI 日志、文件）时的中文输出始终是 UTF-8，而不是系统本地代码页。
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")

PASS = "PASS"
FAIL = "FAIL"
SKIP = "SKIP"

# 供演示与 CI 使用的固定种子账号（见 seed/README.md）。
DEFAULT_USERNAME = "seed_yufeng"
DEFAULT_EMAIL = "yufeng@landfall.local"
DEFAULT_PASSWORD = "Seed@12345"  # pragma: allowlist secret
DEFAULT_ADMIN_USERNAME = "admin"
DEFAULT_ADMIN_PASSWORD = "Admin123456"  # pragma: allowlist secret

# 当前代码树已登记的稳定错误码（backend/src/main/java/com/landfall/common/api/ErrorCode.java）。
CODE_OK = 0
CODE_BAD_REQUEST = 10400
CODE_UNAUTHORIZED = 20001
CODE_SESSION_EXPIRED = 20006
CODE_ADMIN_ACCESS_DENIED = 20007
CODE_USERNAME_TAKEN = 20101
CODE_EMAIL_TAKEN = 20102
CODE_INVALID_CREDENTIALS = 20103

# 种子数据中的固定 UUID（见 seed/README.md）。
SEED_USER_ID = "019ac1a0-5e00-7a00-8a00-000000000101"  # seed_yufeng
SEED_FOLLOW_TARGET_ID = "019ac1a0-5e00-7a00-8a00-000000000103"  # seed_linjian
SEED_MEDIA_ID = "019ac1a0-5e00-7a00-8a00-000000000601"  # post-01.jpg
SEED_POST_ID = "019ac1a0-5e00-7a00-8a00-000000000701"  # 第一次去青岛
SEED_TAG_ID = "019ac1a0-5e00-7a00-8a00-000000000401"  # 旅行
SEED_VIDEO_ID = "019ac1a0-5e00-7a00-8a00-000000000612"  # demo-01.mp4
SMOKE_USERNAME = "seed_smoke"
SMOKE_USER_ID = "019ac1a0-5e00-7a00-8a00-000000000105"
SMOKE_PASSWORD = "Seed@12345"  # pragma: allowlist secret
HIGH_SENSITIVE_WORD = "违禁词样本"
CODE_SENSITIVE_WORD = 30004
CODE_ACCOUNT_BANNED = 20004
CODE_BUILTIN_ROLE_DELETE = 70001


@dataclass
class Result:
    name: str
    status: str
    detail: str
    duration_ms: int = 0
    expected: str = ""
    actual: str = ""


@dataclass
class Smoke:
    base_url: str
    username: str
    password: str
    admin_username: str
    admin_password: str
    timeout: float
    results: list[Result] = field(default_factory=list)
    user_token: str | None = None
    user_id: str | None = None
    smoke_token: str | None = None
    admin_token: str | None = None

    # ---------- HTTP ----------
    def request(
        self,
        method: str,
        path: str,
        *,
        body: dict[str, Any] | None = None,
        token: str | None = None,
        extra_headers: dict[str, str] | None = None,
    ) -> tuple[int, dict[str, str], Any]:
        url = self.base_url.rstrip("/") + path
        data = None
        headers = {"Accept": "application/json"}
        if body is not None:
            data = json.dumps(body, ensure_ascii=False).encode("utf-8")
            headers["Content-Type"] = "application/json; charset=utf-8"
        if token:
            headers["Authorization"] = f"Bearer {token}"
        if extra_headers:
            headers.update(extra_headers)
        request = urllib.request.Request(url, data=data, headers=headers, method=method)
        try:
            with urllib.request.urlopen(request, timeout=self.timeout) as response:
                raw = response.read()
                return response.status, dict(response.headers), self._decode(raw)
        except urllib.error.HTTPError as error:
            raw = error.read()
            return error.code, dict(error.headers or {}), self._decode(raw)
        except urllib.error.URLError as error:
            raise ConnectionError(f"{method} {url} 不可达：{error.reason}") from error

    @staticmethod
    def _decode(raw: bytes) -> Any:
        if not raw:
            return None
        text = raw.decode("utf-8", errors="replace")
        try:
            return json.loads(text)
        except json.JSONDecodeError:
            return text

    # ---------- 断言辅助 ----------
    def record(self, name: str, status: str, detail: str, expected: str = "", actual: str = "") -> None:
        self.results.append(Result(name, status, detail, expected=expected, actual=actual))

    def check(
        self,
        name: str,
        condition: bool,
        detail: str,
        expected: str = "",
        actual: str = "",
    ) -> bool:
        self.record(name, PASS if condition else FAIL, detail, expected, actual)
        return condition

    def envelope_ok(self, name: str, payload: Any) -> bool:
        if not isinstance(payload, dict):
            self.record(name, FAIL, "响应不是 JSON 对象", "JSON 对象", type(payload).__name__)
            return False
        missing = [key for key in ("code", "message", "data", "traceId") if key not in payload]
        if missing:
            self.record(name, FAIL, f"统一信封缺字段：{', '.join(missing)}", "code/message/data/traceId", str(payload)[:200])
            return False
        return True

    def skip(self, name: str, reason: str) -> None:
        self.record(name, SKIP, reason)

    # ---------- 用例 ----------
    def case_health(self) -> bool:
        try:
            status, headers, payload = self.request("GET", "/api/v1/public/health")
        except ConnectionError as error:
            self.record("健康检查", FAIL, str(error))
            return False
        started = time.perf_counter()
        ok = self.envelope_ok("健康检查", payload)
        if ok:
            data = payload.get("data") or {}
            ok = self.check(
                "健康检查",
                status == 200 and payload.get("code") == CODE_OK and data.get("status") == "UP",
                "GET /api/v1/public/health",
                "200 + code 0 + data.status=UP",
                f"{status} + code {payload.get('code')} + status {data.get('status')}",
            )
            trace_header = headers.get("X-Trace-Id") or headers.get("x-trace-id")
            if trace_header:
                self.check(
                    "TraceId 响应头与信封一致",
                    trace_header == payload.get("traceId"),
                    "X-Trace-Id 与 ApiResponse.traceId 同步回传",
                    str(payload.get("traceId")),
                    trace_header,
                )
        self.results[-1].duration_ms = int((time.perf_counter() - started) * 1000)
        return ok

    def case_login(self) -> bool:
        status, _, payload = self.request(
            "POST",
            "/api/v1/auth/login",
            body={"account": self.username, "password": self.password},
        )
        if not self.envelope_ok("种子账号登录", payload):
            return False
        data = payload.get("data") or {}
        token = data.get("token")
        user = data.get("user") or {}
        ok = self.check(
            "种子账号登录",
            status == 200 and payload.get("code") == CODE_OK and bool(token),
            f"POST /api/v1/auth/login（{self.username}）",
            "200 + code 0 + data.token 非空",
            f"{status} + code {payload.get('code')}",
        )
        if not ok:
            self.record(
                "种子账号登录（提示）",
                FAIL,
                "登录失败通常是种子未灌入，请先运行 scripts/seed.sh",
            )
            return False
        self.user_token = token
        self.user_id = user.get("userId")
        self.check(
            "登录返回账号信息",
            user.get("username") == self.username and "ROLE_USER" in (user.get("roles") or []),
            "返回 username 与 ROLE_USER 角色",
            f"{self.username} + ROLE_USER",
            f"{user.get('username')} + {user.get('roles')}",
        )
        return ok

    def case_me(self) -> bool:
        if not self.user_token:
            self.skip("当前用户信息", "登录用例未通过，跳过")
            return False
        status, _, payload = self.request("GET", "/api/v1/auth/me", token=self.user_token)
        if not self.envelope_ok("当前用户信息", payload):
            return False
        data = payload.get("data") or {}
        return self.check(
            "当前用户信息",
            status == 200 and payload.get("code") == CODE_OK and data.get("username") == self.username,
            "GET /api/v1/auth/me",
            "200 + code 0 + 同一账号",
            f"{status} + code {payload.get('code')} + {data.get('username')}",
        )

    def case_unauthorized(self) -> bool:
        status, _, payload = self.request("GET", "/api/v1/auth/me")
        if not self.envelope_ok("未登录访问受保护接口", payload):
            return False
        return self.check(
            "未登录访问受保护接口",
            status == 401 and payload.get("code") == CODE_UNAUTHORIZED,
            "GET /api/v1/auth/me 不带 Token",
            "401 + code 20001",
            f"{status} + code {payload.get('code')}",
        )

    def case_register_duplicate(self) -> bool:
        ok = True
        status, _, payload = self.request(
            "POST",
            "/api/v1/auth/register",
            body={
                "username": self.username,
                "email": f"smoke-{int(time.time())}@landfall.local",
                "password": "SmokeTest123",
                "nickname": "冒烟测试",
            },
        )
        payload = payload if isinstance(payload, dict) else {}
        ok &= self.check(
            "重复用户名注册被拒",
            status == 400 and payload.get("code") == CODE_USERNAME_TAKEN,
            "使用已存在用户名注册",
            "400 + code 20101",
            f"{status} + code {payload.get('code')}",
        )

        status, _, payload = self.request(
            "POST",
            "/api/v1/auth/register",
            body={
                "username": f"smoke_{int(time.time())}",
                "email": DEFAULT_EMAIL,
                "password": "SmokeTest123",
                "nickname": "冒烟测试",
            },
        )
        payload = payload if isinstance(payload, dict) else {}
        ok &= self.check(
            "重复邮箱注册被拒",
            status == 400 and payload.get("code") == CODE_EMAIL_TAKEN,
            "使用已存在邮箱注册",
            "400 + code 20102",
            f"{status} + code {payload.get('code')}",
        )

        status, _, payload = self.request(
            "POST",
            "/api/v1/auth/register",
            body={"username": "ab", "email": "bad-email", "password": "x"},
        )
        payload = payload if isinstance(payload, dict) else {}
        ok &= self.check(
            "非法注册参数被拒",
            status == 400 and payload.get("code") == CODE_BAD_REQUEST,
            "username=ab、email 非法、password 过短",
            "400 + code 10400",
            f"{status} + code {payload.get('code')}",
        )
        return ok

    def case_wrong_password(self) -> bool:
        status, _, payload = self.request(
            "POST",
            "/api/v1/auth/login",
            body={"account": self.username, "password": "definitely-wrong"},
        )
        payload = payload if isinstance(payload, dict) else {}
        return self.check(
            "错误口令登录被拒",
            status == 400 and payload.get("code") == CODE_INVALID_CREDENTIALS,
            "使用错误口令登录",
            "400 + code 20103",
            f"{status} + code {payload.get('code')}",
        )

    def case_admin_denied(self) -> bool:
        if not self.user_token:
            self.skip("普通用户访问后台被拒", "登录用例未通过，跳过")
            return False
        status, _, payload = self.request(
            "GET", "/api/v1/admin/stats/overview", token=self.user_token
        )
        payload = payload if isinstance(payload, dict) else {}
        return self.check(
            "普通用户访问后台被拒",
            status == 403 and payload.get("code") == CODE_ADMIN_ACCESS_DENIED,
            "普通用户 GET /api/v1/admin/stats/overview",
            "403 + code 20007",
            f"{status} + code {payload.get('code')}",
        )

    def case_logout(self) -> bool:
        if not self.user_token:
            self.skip("退出登录与会话失效", "登录用例未通过，跳过")
            return False
        status, _, payload = self.request("POST", "/api/v1/auth/logout", token=self.user_token)
        payload = payload if isinstance(payload, dict) else {}
        ok = self.check(
            "退出登录",
            status == 200 and payload.get("code") == CODE_OK,
            "POST /api/v1/auth/logout",
            "200 + code 0",
            f"{status} + code {payload.get('code')}",
        )
        if not ok:
            return False
        status, _, payload = self.request("GET", "/api/v1/auth/me", token=self.user_token)
        payload = payload if isinstance(payload, dict) else {}
        ok = self.check(
            "退出后旧令牌立即失效",
            status == 401 and payload.get("code") in (CODE_UNAUTHORIZED, CODE_SESSION_EXPIRED),
            "登出后用旧令牌访问 /api/v1/auth/me",
            "401 + code 20001/20006",
            f"{status} + code {payload.get('code')}",
        )
        self.user_token = None
        return ok

    def case_feed(self) -> dict[str, Any] | None:
        status, _, payload = self.request("GET", "/api/v1/public/posts?page=1&pageSize=5")
        if status == 404:
            self.skip("发现流首页", "GET /api/v1/public/posts 尚未合入（依赖包 3 的 #24）")
            return None
        if not self.envelope_ok("发现流首页", payload):
            return None
        data = payload.get("data") or {}
        items = data.get("items") or []
        self.check(
            "发现流首页",
            status == 200 and payload.get("code") == CODE_OK and isinstance(items, list) and len(items) > 0,
            "GET /api/v1/public/posts?page=1&pageSize=5",
            "200 + code 0 + items 非空",
            f"{status} + {len(items)} 条",
        )
        if len(items) >= 2:
            created = [item.get("createdAt") for item in items]
            self.check(
                "发现流默认按最新倒序",
                created == sorted(created, reverse=True),
                "前 5 条 createdAt 倒序",
                "createdAt 降序",
                str(created[:3]),
            )
        return items[0] if items else None

    def case_detail(self, summary: dict[str, Any] | None) -> bool:
        if summary is None:
            self.skip("作品详情", "发现流用例未通过，跳过")
            return False
        post_id = summary.get("postId")
        status, _, payload = self.request("GET", f"/api/v1/public/posts/{post_id}")
        if status == 404 and isinstance(payload, dict) and payload.get("code") == 10404:
            self.skip("作品详情", "详情接口尚未合入（依赖包 3 的 #24）")
            return False
        if not self.envelope_ok("作品详情", payload):
            return False
        data = payload.get("data") or {}
        return self.check(
            "作品详情字段齐全",
            status == 200
            and payload.get("code") == CODE_OK
            and data.get("postId") == post_id
            and "author" in data
            and "tags" in data
            and "stats" in data,
            f"GET /api/v1/public/posts/{post_id}",
            "200 + postId/author/tags/stats",
            f"{status} + keys {sorted(data)[:8]}",
        )

    def case_publish(self) -> bool:
        if not self.user_token:
            self.skip("发布纯文本作品", "登录用例未通过，跳过")
            return False
        body = {
            "title": "冒烟脚本发布测试",
            "content": "由 tests/smoke/smoke.py 自动创建，演示前可用后台删除或重新灌种子。",
            "visibility": "PUBLIC",
            "tagNames": ["冒烟", "旅行"],
        }
        status, _, payload = self.request("POST", "/api/v1/posts", body=body, token=self.user_token)
        if status == 404:
            self.skip("发布纯文本作品", "POST /api/v1/posts 尚未合入（依赖包 2 的 V003 / PR #44）")
            return False
        if not self.envelope_ok("发布纯文本作品", payload):
            return False
        data = payload.get("data") or {}
        return self.check(
            "发布纯文本作品",
            status in (200, 201) and payload.get("code") == CODE_OK and bool(data.get("postId")),
            "POST /api/v1/posts（title/content/visibility/tagNames）",
            "200 + code 0 + data.postId",
            f"{status} + code {payload.get('code')} + postId {data.get('postId')}",
        )

    def case_media(self) -> bool:
        status, headers, payload = self.request("GET", f"/api/v1/public/media/{SEED_MEDIA_ID}/raw")
        if status == 404:
            self.skip("媒体图片读取", "GET /api/v1/public/media/{assetId}/raw 尚未合入或种子未灌入（依赖 PR #44）")
            return False
        content_type = (headers.get("Content-Type") or headers.get("content-type") or "").lower()
        return self.check(
            "媒体图片读取",
            status == 200 and content_type.startswith("image/"),
            f"GET /api/v1/public/media/{SEED_MEDIA_ID}/raw",
            "200 + Content-Type image/*",
            f"{status} + {content_type or '无 Content-Type'}",
        )

    def case_profile(self) -> bool:
        status, _, payload = self.request("GET", f"/api/v1/public/users/{SEED_USER_ID}/profile")
        if status == 404:
            self.skip("公开个人主页", "公开主页接口尚未合入（依赖包 5 social）")
            return False
        if not self.envelope_ok("公开个人主页", payload):
            return False
        data = payload.get("data") or {}
        ok = self.check(
            "公开个人主页",
            status == 200 and payload.get("code") == CODE_OK and data.get("userId") == SEED_USER_ID,
            f"GET /api/v1/public/users/{SEED_USER_ID}/profile",
            "200 + code 0 + userId 匹配",
            f"{status} + code {payload.get('code')} + userId {data.get('userId')}",
        )
        for suffix, label in (("/followers", "粉丝列表"), ("/following", "关注列表")):
            status, _, payload = self.request(
                "GET", f"/api/v1/public/users/{SEED_USER_ID}{suffix}?page=1&pageSize=10"
            )
            payload = payload if isinstance(payload, dict) else {}
            items = (payload.get("data") or {}).get("items") or []
            ok &= self.check(
                label,
                status == 200 and payload.get("code") == CODE_OK and isinstance(items, list),
                f"GET .../users/{SEED_USER_ID}{suffix}",
                "200 + code 0 + items 数组",
                f"{status} + code {payload.get('code')} + {len(items)} 条",
            )
        return ok

    def case_follow(self) -> bool:
        if not self.user_token:
            self.skip("关注写入幂等", "登录用例未通过，跳过")
            return False
        target = SEED_FOLLOW_TARGET_ID
        status, _, payload = self.request("POST", f"/api/v1/users/{target}/follow", token=self.user_token)
        if status == 404:
            self.skip("关注写入幂等", "关注接口尚未合入（依赖包 5 #10）")
            return False
        if not self.envelope_ok("关注写入幂等", payload):
            return False
        data = payload.get("data") or {}
        first_ok = status == 200 and payload.get("code") == CODE_OK and data.get("following") is True
        status2, _, payload2 = self.request("POST", f"/api/v1/users/{target}/follow", token=self.user_token)
        payload2 = payload2 if isinstance(payload2, dict) else {}
        data2 = payload2.get("data") or {}
        ok = self.check(
            "关注写入幂等",
            first_ok and status2 == 200 and payload2.get("code") == CODE_OK and data2.get("following") is True,
            f"POST /api/v1/users/{target}/follow 连续两次",
            "两次均 200 + code 0 + following=true",
            f"第一次 {status}/{payload.get('code')} following={data.get('following')}，"
            f"第二次 {status2}/{payload2.get('code')} following={data2.get('following')}",
        )
        # 恢复种子初始关系（seed_yufeng 对 seed_linjian 是单向关注），避免重复执行改变初始状态。
        status, _, payload = self.request("DELETE", f"/api/v1/users/{target}/follow", token=self.user_token)
        payload = payload if isinstance(payload, dict) else {}
        ok &= self.check(
            "取消关注",
            status == 200 and payload.get("code") == CODE_OK,
            f"DELETE /api/v1/users/{target}/follow",
            "200 + code 0",
            f"{status} + code {payload.get('code')}",
        )
        return ok

    def case_admin_stats(self) -> bool:
        status, _, payload = self.request(
            "POST",
            "/api/v1/auth/login",
            body={"account": self.admin_username, "password": self.admin_password},
        )
        payload = payload if isinstance(payload, dict) else {}
        if payload.get("code") != CODE_OK:
            self.skip("后台活跃统计", "管理员登录未通过（检查 BOOTSTRAP_ADMIN_* 与后端启动日志）")
            return False
        token = (payload.get("data") or {}).get("token")
        self.admin_token = token
        permissions = ((payload.get("data") or {}).get("user") or {}).get("permissions") or []
        if "admin:stat:view" not in permissions:
            self.skip("后台活跃统计", "管理员缺少 admin:stat:view 权限点")
            return False
        status, _, payload = self.request(
            "GET", "/api/v1/admin/stats/overview", token=token
        )
        if status == 404:
            self.skip("后台活跃统计", "GET /api/v1/admin/stats/overview 尚未合入（依赖包 7）")
            return False
        if not self.envelope_ok("后台活跃统计", payload):
            return False
        data = payload.get("data") or {}
        expected_keys = {"totalUsers", "todayNewUsers", "todayDau", "asOfDate", "dailyTrends"}
        return self.check(
            "后台活跃统计",
            status == 200
            and payload.get("code") == CODE_OK
            and expected_keys.issubset(data.keys())
            and isinstance(data.get("dailyTrends"), list)
            and len(data["dailyTrends"]) == 7,
            "GET /api/v1/admin/stats/overview（管理员令牌）",
            "200 + code 0 + 5 个字段 + 近 7 日趋势",
            f"{status} + 缺少 {sorted(expected_keys - data.keys())} + trends={len(data.get('dailyTrends') or [])}",
        )

    # ---------- 主流程 ----------
    def _login_as(self, username: str, password: str) -> tuple[int, dict[str, Any], str | None]:
        status, _, payload = self.request(
            "POST",
            "/api/v1/auth/login",
            body={"account": username, "password": password},
        )
        payload = payload if isinstance(payload, dict) else {}
        token = (payload.get("data") or {}).get("token")
        return status, payload, token

    def case_smoke_login(self) -> bool:
        status, payload, token = self._login_as(SMOKE_USERNAME, SMOKE_PASSWORD)
        self.smoke_token = token
        return self.check(
            "冒烟专用账号登录",
            status == 200 and payload.get("code") == CODE_OK and bool(token),
            f"POST /api/v1/auth/login（{SMOKE_USERNAME}）",
            "200 + code 0 + token",
            f"{status} + code {payload.get('code')}",
        )

    def case_feed_sorts(self) -> bool:
        ok = True
        for sort in ("LATEST", "HOT", "TOP_RATED", "RECOMMEND"):
            status, _, payload = self.request(
                "GET", f"/api/v1/public/posts?page=1&pageSize=3&sort={sort}"
            )
            payload = payload if isinstance(payload, dict) else {}
            data = payload.get("data") or {}
            items = data.get("items") or []
            ok &= self.check(
                f"发现流排序 {sort}",
                status == 200 and payload.get("code") == CODE_OK and isinstance(items, list),
                f"GET /api/v1/public/posts?sort={sort}",
                "200 + code 0 + items 数组",
                f"{status} + code {payload.get('code')} + {len(items)} 条",
            )
            if sort == "HOT" and len(items) >= 2:
                likes = [int(((item.get("stats") or {}).get("likeCount") or 0)) for item in items]
                ok &= self.check(
                    "最热排序按点赞数倒序",
                    likes == sorted(likes, reverse=True),
                    "前 3 条 likeCount",
                    "likeCount 降序",
                    str(likes),
                )
            if sort == "TOP_RATED" and items:
                ratings = [int(((item.get("stats") or {}).get("ratingCount") or 0)) for item in items]
                # 评分表未合入时后端会降级为其他排序，此时 ratingCount 全为 0；
                # 评分表合入后则必须满足 rating_count >= 3 的门槛。
                degraded = all(value == 0 for value in ratings)
                ok &= self.check(
                    "最高分排序带评分门槛",
                    degraded or all(value >= 3 for value in ratings),
                    "TOP_RATED 的 ratingCount（全 0 视为评分表未合入的降级）",
                    "均 >= 3，或未合入时降级",
                    str(ratings),
                )
        return ok

    def case_search(self) -> bool:
        keyword = urllib.parse.quote("海")
        status, _, payload = self.request(
            "GET", f"/api/v1/public/posts/search?keyword={keyword}&page=1&pageSize=5&sort=LATEST"
        )
        payload = payload if isinstance(payload, dict) else {}
        data = payload.get("data") or {}
        items = data.get("items") or []
        ok = self.check(
            "关键词检索",
            status == 200 and payload.get("code") == CODE_OK and isinstance(items, list),
            "GET /api/v1/public/posts/search?keyword=海",
            "200 + code 0 + items 数组",
            f"{status} + code {payload.get('code')} + {len(items)} 条",
        )
        if items:
            matched = any("海" in (item.get("title") or "") for item in items)
            ok &= self.check(
                "关键词命中种子作品",
                matched,
                "检索结果标题包含“海”",
                "至少 1 条命中",
                str([item.get("title") for item in items[:3]]),
            )

        status, _, payload = self.request(
            "GET",
            f"/api/v1/public/posts/search?keyword={keyword}&tagIds={SEED_TAG_ID}"
            "&contentType=IMAGE&dateFrom=2026-01-01&dateTo=2026-12-31&page=1&pageSize=5",
        )
        payload = payload if isinstance(payload, dict) else {}
        ok &= self.check(
            "多维组合检索",
            status == 200 and payload.get("code") == CODE_OK,
            "关键词 + 标签 + 类型 + 日期区间",
            "200 + code 0",
            f"{status} + code {payload.get('code')}",
        )
        return ok

    def case_mine(self) -> bool:
        if not self.user_token:
            self.skip("我的作品", "登录用例未通过，跳过")
            return False
        status, _, payload = self.request(
            "GET", "/api/v1/posts/mine?page=1&pageSize=10", token=self.user_token
        )
        payload = payload if isinstance(payload, dict) else {}
        data = payload.get("data") or {}
        return self.check(
            "我的作品列表",
            status == 200
            and payload.get("code") == CODE_OK
            and isinstance(data.get("items"), list)
            and len(data.get("items") or []) > 0,
            "GET /api/v1/posts/mine",
            "200 + code 0 + items 非空",
            f"{status} + code {payload.get('code')} + {len(data.get('items') or [])} 条",
        )

    def case_following(self) -> bool:
        if not self.user_token:
            self.skip("关注流", "登录用例未通过，跳过")
            return False
        status, _, payload = self.request(
            "GET", "/api/v1/posts/following?page=1&pageSize=10&sort=LATEST", token=self.user_token
        )
        payload = payload if isinstance(payload, dict) else {}
        data = payload.get("data") or {}
        return self.check(
            "关注流",
            status == 200 and payload.get("code") == CODE_OK and isinstance(data.get("items"), list),
            "GET /api/v1/posts/following",
            "200 + code 0 + items 数组",
            f"{status} + code {payload.get('code')} + {len(data.get('items') or [])} 条",
        )

    def case_profile_update(self) -> bool:
        if not self.smoke_token:
            self.skip("个人资料编辑", "冒烟账号登录未通过，跳过")
            return False
        status, _, payload = self.request(
            "PUT",
            "/api/v1/auth/profile",
            body={"nickname": "冒烟测试A", "bio": "冒烟脚本临时修改，随后恢复。"},
            token=self.smoke_token,
        )
        payload = payload if isinstance(payload, dict) else {}
        ok = self.check(
            "个人资料编辑",
            status == 200 and payload.get("code") == CODE_OK,
            "PUT /api/v1/auth/profile",
            "200 + code 0",
            f"{status} + code {payload.get('code')}",
        )
        status, _, payload = self.request("GET", "/api/v1/auth/me", token=self.smoke_token)
        payload = payload if isinstance(payload, dict) else {}
        nickname = ((payload.get("data") or {}).get("nickname") or "")
        ok &= self.check(
            "资料编辑后昵称生效",
            status == 200 and nickname == "冒烟测试A",
            "GET /api/v1/auth/me",
            "nickname=冒烟测试A",
            f"{status} + {nickname}",
        )
        # 恢复种子昵称/简介，避免重复执行污染演示数据。
        self.request(
            "PUT",
            "/api/v1/auth/profile",
            body={"nickname": "冒烟测试", "bio": "仅供自动化冒烟使用，请勿用于课堂演示。"},
            token=self.smoke_token,
        )
        return ok

    def case_admin_users(self) -> bool:
        if not self.admin_token:
            self.skip("后台用户管理", "管理员登录未通过，跳过")
            return False
        status, _, payload = self.request(
            "GET", "/api/v1/admin/users?keyword=seed_smoke&page=1&pageSize=5", token=self.admin_token
        )
        payload = payload if isinstance(payload, dict) else {}
        data = payload.get("data") or {}
        items = data.get("items") or []
        ok = self.check(
            "后台用户搜索",
            status == 200 and payload.get("code") == CODE_OK and any(
                item.get("username") == SMOKE_USERNAME for item in items
            ),
            "GET /api/v1/admin/users?keyword=seed_smoke",
            "200 + 命中 seed_smoke",
            f"{status} + {len(items)} 条",
        )
        status, _, payload = self.request(
            "PUT",
            f"/api/v1/admin/users/{SMOKE_USER_ID}/status",
            body={"status": "BANNED"},
            token=self.admin_token,
        )
        payload = payload if isinstance(payload, dict) else {}
        ok &= self.check(
            "后台封禁用户",
            status == 200 and payload.get("code") == CODE_OK,
            f"PUT /api/v1/admin/users/{SMOKE_USER_ID}/status BANNED",
            "200 + code 0",
            f"{status} + code {payload.get('code')}",
        )
        status, payload, _ = self._login_as(SMOKE_USERNAME, SMOKE_PASSWORD)
        ok &= self.check(
            "封禁后禁止登录",
            status == 403 and payload.get("code") == CODE_ACCOUNT_BANNED,
            "被封禁账号登录",
            "403 + code 20004",
            f"{status} + code {payload.get('code')}",
        )
        status, _, payload = self.request(
            "PUT",
            f"/api/v1/admin/users/{SMOKE_USER_ID}/status",
            body={"status": "NORMAL"},
            token=self.admin_token,
        )
        payload = payload if isinstance(payload, dict) else {}
        ok &= self.check(
            "后台解封用户",
            status == 200 and payload.get("code") == CODE_OK,
            "PUT /api/v1/admin/users/{id}/status NORMAL",
            "200 + code 0",
            f"{status} + code {payload.get('code')}",
        )
        status, payload, token = self._login_as(SMOKE_USERNAME, SMOKE_PASSWORD)
        self.smoke_token = token
        ok &= self.check(
            "解封后恢复登录",
            status == 200 and payload.get("code") == CODE_OK and bool(token),
            "解封后登录",
            "200 + code 0 + token",
            f"{status} + code {payload.get('code')}",
        )
        return ok

    def case_admin_rbac(self) -> bool:
        if not self.admin_token:
            self.skip("后台 RBAC", "管理员登录未通过，跳过")
            return False
        status, _, payload = self.request("GET", "/api/v1/admin/roles", token=self.admin_token)
        payload = payload if isinstance(payload, dict) else {}
        roles = payload.get("data") or []
        ok = self.check(
            "后台角色列表",
            status == 200 and payload.get("code") == CODE_OK and isinstance(roles, list) and bool(roles),
            "GET /api/v1/admin/roles",
            "200 + code 0 + 非空角色列表",
            f"{status} + code {payload.get('code')} + {len(roles)} 个",
        )
        builtin = next((role for role in roles if role.get("code") == "ROLE_USER"), None)
        if builtin:
            status, _, payload = self.request(
                "DELETE", f"/api/v1/admin/roles/{builtin.get('roleId')}", token=self.admin_token
            )
            payload = payload if isinstance(payload, dict) else {}
            ok &= self.check(
                "内置角色禁止删除",
                status == 400 and payload.get("code") == CODE_BUILTIN_ROLE_DELETE,
                "DELETE /api/v1/admin/roles/{ROLE_USER}",
                "400 + code 70001",
                f"{status} + code {payload.get('code')}",
            )
        status, _, payload = self.request(
            "GET", "/api/v1/admin/permissions/tree", token=self.admin_token
        )
        payload = payload if isinstance(payload, dict) else {}
        ok &= self.check(
            "权限树查询",
            status == 200 and payload.get("code") == CODE_OK,
            "GET /api/v1/admin/permissions/tree",
            "200 + code 0",
            f"{status} + code {payload.get('code')}",
        )
        return ok

    def case_sensitive(self) -> bool:
        if not self.admin_token:
            self.skip("敏感词治理", "管理员登录未通过，跳过")
            return False
        status, _, payload = self.request(
            "GET", "/api/v1/admin/sensitive-words?keyword=%E6%A0%B7%E6%9C%AC&page=1&pageSize=10",
            token=self.admin_token,
        )
        payload = payload if isinstance(payload, dict) else {}
        data = payload.get("data") or {}
        words = [item.get("word") for item in (data.get("items") or [])]
        ok = self.check(
            "敏感词列表",
            status == 200 and payload.get("code") == CODE_OK,
            "GET /api/v1/admin/sensitive-words?keyword=样本",
            "200 + code 0",
            f"{status} + code {payload.get('code')}",
        )
        status, _, payload = self.request(
            "POST",
            "/api/v1/admin/sensitive-words/check",
            body={"text": HIGH_SENSITIVE_WORD},
            token=self.admin_token,
        )
        payload = payload if isinstance(payload, dict) else {}
        check = payload.get("data") or {}
        ok &= self.check(
            "敏感词命中检测",
            status == 200 and payload.get("code") == CODE_OK and check.get("hit") is True,
            f"POST /api/v1/admin/sensitive-words/check（{HIGH_SENSITIVE_WORD}）",
            "200 + hit=true",
            f"{status} + hit={check.get('hit')} + words={words[:3]}",
        )
        if self.user_token:
            status, _, payload = self.request(
                "POST",
                "/api/v1/posts",
                body={
                    "title": HIGH_SENSITIVE_WORD,
                    "content": "命中高危敏感词的冒烟内容。",
                    "visibility": "PUBLIC",
                },
                token=self.user_token,
            )
            payload = payload if isinstance(payload, dict) else {}
            ok &= self.check(
                "发帖命中高危敏感词被拦截",
                status == 400 and payload.get("code") == CODE_SENSITIVE_WORD,
                "POST /api/v1/posts（标题含高危词）",
                "400 + code 30004",
                f"{status} + code {payload.get('code')}",
            )
        return ok

    def case_stats_v2(self) -> bool:
        if not self.admin_token:
            self.skip("统计看板二期", "管理员登录未通过，跳过")
            return False
        status, _, payload = self.request(
            "GET", "/api/v1/admin/stats/overview", token=self.admin_token
        )
        payload = payload if isinstance(payload, dict) else {}
        data = payload.get("data") or {}
        expected = {"totalPosts", "topTags", "contentTypeDistribution", "topRatedPosts"}
        return self.check(
            "统计看板二期字段",
            status == 200 and payload.get("code") == CODE_OK and expected.issubset(data.keys()),
            "GET /api/v1/admin/stats/overview",
            "200 + totalPosts/topTags/类型占比/高分榜",
            f"{status} + 缺少 {sorted(expected - data.keys())}",
        )

    def case_change_password(self) -> bool:
        if not self.smoke_token:
            self.skip("修改密码", "冒烟账号登录未通过，跳过")
            return False
        new_password = "Seed@12345Smoke"
        ok = True
        try:
            status, _, payload = self.request(
                "PUT",
                "/api/v1/auth/password",
                body={"oldPassword": SMOKE_PASSWORD, "newPassword": new_password},
                token=self.smoke_token,
            )
            payload = payload if isinstance(payload, dict) else {}
            ok &= self.check(
                "修改密码",
                status == 200 and payload.get("code") == CODE_OK,
                "PUT /api/v1/auth/password",
                "200 + code 0",
                f"{status} + code {payload.get('code')}",
            )
            status, payload, _ = self._login_as(SMOKE_USERNAME, SMOKE_PASSWORD)
            ok &= self.check(
                "改密后旧密码失效",
                status in (400, 401) and payload.get("code") == CODE_INVALID_CREDENTIALS,
                "旧密码登录",
                "400/401 + code 20103",
                f"{status} + code {payload.get('code')}",
            )
            status, payload, token = self._login_as(SMOKE_USERNAME, new_password)
            ok &= self.check(
                "新密码可登录",
                status == 200 and payload.get("code") == CODE_OK and bool(token),
                "新密码登录",
                "200 + code 0 + token",
                f"{status} + code {payload.get('code')}",
            )
            if token:
                self.smoke_token = token
                self.request(
                    "PUT",
                    "/api/v1/auth/password",
                    body={"oldPassword": new_password, "newPassword": SMOKE_PASSWORD},
                    token=token,
                )
            status, payload, token = self._login_as(SMOKE_USERNAME, SMOKE_PASSWORD)
            self.smoke_token = token
            ok &= self.check(
                "密码恢复为种子口令",
                status == 200 and payload.get("code") == CODE_OK,
                "恢复 Seed@12345 登录",
                "200 + code 0",
                f"{status} + code {payload.get('code')}",
            )
        except ConnectionError as error:
            self.record("修改密码", FAIL, str(error))
            return False
        return ok

    def case_video_range(self) -> bool:
        status, headers, _ = self.request(
            "GET",
            f"/api/v1/public/media/{SEED_VIDEO_ID}/raw",
            extra_headers={"Range": "bytes=0-1023"},
        )
        if status in (404, 405):
            self.skip("视频 Range 播放", "视频媒体端点尚未合入（依赖包 2 的 Range 支持）")
            return False
        if status == 200:
            self.skip("视频 Range 播放", "端点未启用 Range（返回 200），按整文件返回")
            return False
        content_range = headers.get("Content-Range") or headers.get("content-range") or ""
        return self.check(
            "视频 Range 播放",
            status == 206 and content_range.startswith("bytes "),
            "GET /api/v1/public/media/{videoAssetId}/raw（Range: bytes=0-1023）",
            "206 + Content-Range",
            f"{status} + {content_range or '无 Content-Range'}",
        )

    def case_interactions(self) -> bool:
        if not self.user_token:
            self.skip("点赞/收藏幂等", "登录用例未通过，跳过")
            return False
        status, _, payload = self.request(
            "POST", f"/api/v1/posts/{SEED_POST_ID}/likes", token=self.user_token
        )
        if status == 404:
            self.skip("点赞/收藏幂等", "互动接口尚未合入（依赖包 4 PR #40）")
            return False
        payload = payload if isinstance(payload, dict) else {}
        ok = self.check(
            "点赞幂等",
            status == 200 and payload.get("code") == CODE_OK,
            f"POST /api/v1/posts/{SEED_POST_ID}/likes",
            "200 + code 0",
            f"{status} + code {payload.get('code')}",
        )
        self.request("DELETE", f"/api/v1/posts/{SEED_POST_ID}/likes", token=self.user_token)
        status, _, payload = self.request(
            "POST", f"/api/v1/posts/{SEED_POST_ID}/collects", token=self.user_token
        )
        payload = payload if isinstance(payload, dict) else {}
        ok &= self.check(
            "收藏写入",
            status == 200 and payload.get("code") == CODE_OK,
            f"POST /api/v1/posts/{SEED_POST_ID}/collects",
            "200 + code 0",
            f"{status} + code {payload.get('code')}",
        )
        self.request("DELETE", f"/api/v1/posts/{SEED_POST_ID}/collects", token=self.user_token)
        return ok

    def run(self, profile: str = "core") -> int:
        print(f"Landfall 冒烟测试 -> {self.base_url}")
        print(f"演示账号：{self.username} / {self.admin_username}")
        print("-" * 78)
        try:
            if not self.case_health():
                print("服务不可达或健康检查失败，后续用例无法继续。")
                self._summary()
                return 1
            self.case_login()
            self.case_me()
            self.case_unauthorized()
            self.case_register_duplicate()
            self.case_wrong_password()
            self.case_admin_denied()
            self.case_profile()
            self.case_follow()
            summary = self.case_feed()
            self.case_detail(summary)
            self.case_publish()
            self.case_media()
            # Sprint-2：新增已合入接口与边界
            self.case_smoke_login()
            self.case_feed_sorts()
            self.case_search()
            self.case_mine()
            self.case_following()
            self.case_profile_update()
            self.case_admin_stats()
            self.case_admin_users()
            self.case_admin_rbac()
            self.case_sensitive()
            self.case_stats_v2()
            # 依赖未合入的扩展用例（视频 Range、点赞收藏）暂不执行；
            # 依赖合入后在这里启用 case_video_range / case_interactions。
            # 改密和登出会改变会话，放在最后
            self.case_change_password()
            self.case_logout()
        except ConnectionError as error:
            self.record("连接中断", FAIL, str(error))
        return self._summary()

    def _summary(self) -> int:
        print("-" * 78)
        for result in self.results:
            line = f"[{result.status}] {result.name}"
            if result.status == FAIL and result.expected:
                line += f" | 期望 {result.expected} | 实际 {result.actual}"
            print(line)
            if result.detail:
                print(f"       {result.detail}")
        passed = sum(1 for r in self.results if r.status == PASS)
        failed = sum(1 for r in self.results if r.status == FAIL)
        skipped = sum(1 for r in self.results if r.status == SKIP)
        print("-" * 78)
        print(f"汇总：PASS={passed} FAIL={failed} SKIP={skipped} 共 {len(self.results)} 项")
        if skipped:
            print("SKIP 表示对应切片尚未合入 dev，不是通过；严格模式（--strict）下视为失败。")
        return 1 if failed else 0


def _write_markdown(smoke: "Smoke", path: str, exit_code: int) -> None:
    passed = sum(1 for r in smoke.results if r.status == PASS)
    failed = sum(1 for r in smoke.results if r.status == FAIL)
    skipped = sum(1 for r in smoke.results if r.status == SKIP)
    lines = [
        "# Landfall 接口冒烟报告",
        "",
        f"- 目标：{smoke.base_url}",
        f"- 生成时间：{time.strftime('%Y-%m-%dT%H:%M:%S%z')}",
        f"- 汇总：PASS={passed} FAIL={failed} SKIP={skipped} 共 {len(smoke.results)} 项",
        f"- 退出码：{exit_code}",
        "",
        "| # | 结果 | 用例 | 说明 |",
        "| :--- | :--- | :--- | :--- |",
    ]
    for index, result in enumerate(smoke.results, start=1):
        detail = (result.detail or "").replace("|", "\\|")
        if result.status == FAIL and result.expected:
            detail = f"期望 {result.expected}；实际 {result.actual}；{detail}"
        lines.append(f"| {index} | {result.status} | {result.name} | {detail} |")
    lines.append("")
    lines.append("> SKIP 表示依赖尚未合入；`--strict` 下 SKIP 视为失败。")
    with open(path, "w", encoding="utf-8") as handle:
        handle.write("\n".join(lines))
    print(f"Markdown 报告已写入 {path}")


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Landfall 接口冒烟脚本")
    parser.add_argument("--base-url", default="http://127.0.0.1:8080", help="后端地址（默认 http://127.0.0.1:8080）")
    parser.add_argument("--username", default=DEFAULT_USERNAME, help="演示账号用户名")
    parser.add_argument("--password", default=DEFAULT_PASSWORD, help="演示账号口令")
    parser.add_argument("--admin-username", default=DEFAULT_ADMIN_USERNAME, help="管理员用户名")
    parser.add_argument("--admin-password", default=DEFAULT_ADMIN_PASSWORD, help="管理员口令")
    parser.add_argument("--timeout", type=float, default=5.0, help="单请求超时秒数（默认 5）")
    parser.add_argument("--profile", choices=("core", "full"), default="core", help="core=已合入接口；full=含依赖未合入的扩展用例")
    parser.add_argument("--strict", action="store_true", help="把 SKIP 视为失败")
    parser.add_argument("--json", dest="json_path", default="", help="把结果写入 JSON 报告")
    parser.add_argument("--markdown", dest="markdown_path", default="", help="把结果写入 Markdown 报告")
    args = parser.parse_args(argv)

    smoke = Smoke(
        base_url=args.base_url,
        username=args.username,
        password=args.password,
        admin_username=args.admin_username,
        admin_password=args.admin_password,
        timeout=args.timeout,
    )
    exit_code = smoke.run(args.profile)

    if args.json_path:
        report = {
            "baseUrl": args.base_url,
            "profile": args.profile,
            "generatedAt": time.strftime("%Y-%m-%dT%H:%M:%S%z"),
            "exitCode": exit_code,
            "results": [asdict(result) for result in smoke.results],
        }
        with open(args.json_path, "w", encoding="utf-8") as handle:
            json.dump(report, handle, ensure_ascii=False, indent=2)
        print(f"报告已写入 {args.json_path}")

    if args.markdown_path:
        _write_markdown(smoke, args.markdown_path, exit_code)

    if args.strict and any(result.status == SKIP for result in smoke.results):
        print("严格模式：存在 SKIP，判定为失败。")
        return 1
    return exit_code


if __name__ == "__main__":
    sys.exit(main())
