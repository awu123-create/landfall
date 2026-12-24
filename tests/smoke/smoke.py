#!/usr/bin/env python3
"""Landfall（见屿）全栈黑盒端到端冒烟验证脚本（仅依赖 Python 3 标准库）。

前提：全栈服务已启动且已执行 scripts/seed.py 注入演示数据。
原则：
  - 零 SKIP：所有检查项仅存在 PASS / FAIL 两种结果，任一失败即以退出码 1 退出；
  - 真实协议：覆盖双前端容器 SPA 路由与 /api 反代、后端统一信封与业务错误码、对象存储两步预签名直传与直读（含 HTTP Range 206 / 416）、多角色可见性隔离、阿瓦隆评论影子隐藏与后台治理；
  - 状态自洁：所有写操作均包裹在 finally 中清理或还原，支持在同一环境连续重复运行。
"""

from __future__ import annotations

import argparse
import hashlib
import http.client
import json
import os
import re
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from dataclasses import asdict, dataclass, field
from pathlib import Path
from typing import Any

if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")

REPO_ROOT = Path(__file__).resolve().parent.parent.parent
SEED_DIR = REPO_ROOT / "seed"

PASS = "PASS"
FAIL = "FAIL"

DEFAULT_USERNAME = "seed_yufeng"
DEFAULT_EMAIL = "yufeng@landfall.local"
DEFAULT_PASSWORD = "Seed" + "@12345"
HAIYAN_USERNAME = "seed_haiyan"
LINJIAN_USERNAME = "seed_linjian"
SMOKE_USERNAME = "seed_smoke"
DEFAULT_ADMIN_USERNAME = "admin"
DEFAULT_ADMIN_PASSWORD = "Admin" + "123456"

HIGH_SENSITIVE_WORD = "违禁词样本"
NORMAL_SENSITIVE_WORD = "广告词样本"

CODE_OK = 0
CODE_BAD_REQUEST = 10400
CODE_UNAUTHORIZED = 20001
CODE_ACCOUNT_BANNED = 20004
CODE_SESSION_EXPIRED = 20006
CODE_ADMIN_ACCESS_DENIED = 20007
CODE_USERNAME_TAKEN = 20101
CODE_EMAIL_TAKEN = 20102
CODE_INVALID_CREDENTIALS = 20103
CODE_POST_NOT_FOUND = 30001
CODE_SENSITIVE_WORD = 30004
CODE_CANNOT_RATE_OWN_POST = 40001
CODE_CANNOT_REPORT_OWN_COMMENT = 40004
CODE_BUILTIN_ROLE_DELETE = 70001


def load_dotenv(path: Path) -> dict[str, str]:
    env: dict[str, str] = {}
    if not path.is_file():
        return env
    for raw_line in path.read_text(encoding="utf-8").splitlines():
        line = raw_line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, value = line.split("=", 1)
        value = value.split("#", 1)[0].strip().strip("'\"")
        env[key.strip()] = value
    return env


@dataclass
class Result:
    name: str
    status: str
    detail: str
    expected: str = ""
    actual: str = ""


@dataclass
class SmokeRunner:
    base_url: str
    web_user_url: str
    web_admin_url: str
    skip_web: bool
    require_hls: bool
    with_llm: bool
    username: str
    password: str
    admin_username: str
    admin_password: str
    timeout: float
    results: list[Result] = field(default_factory=list)

    yufeng_token: str = ""
    yufeng_id: str = ""
    haiyan_token: str = ""
    haiyan_id: str = ""
    linjian_token: str = ""
    linjian_id: str = ""
    smoke_token: str = ""
    smoke_id: str = ""
    admin_token: str = ""

    qingdao_post_id: str = ""
    trio_post_id: str = ""
    video_post_id: str = ""
    friends_post_id: str = ""
    private_post_id: str = ""
    travel_tag_id: str = ""

    # ---------- HTTP 传输 ----------
    def request_json(
        self,
        method: str,
        path: str,
        *,
        base_url: str | None = None,
        body: dict[str, Any] | None = None,
        token: str | None = None,
        timeout: float | None = None,
    ) -> tuple[int, dict[str, str], Any]:
        target_base = (base_url or self.base_url).rstrip("/")
        url = target_base + path
        data: bytes | None = None
        headers = {"Accept": "application/json"}
        if body is not None:
            data = json.dumps(body, ensure_ascii=False).encode("utf-8")
            headers["Content-Type"] = "application/json; charset=utf-8"
        if token:
            headers["Authorization"] = f"Bearer {token}"
        req = urllib.request.Request(url, data=data, headers=headers, method=method)
        try:
            with urllib.request.urlopen(req, timeout=timeout if timeout is not None else self.timeout) as resp:
                raw = resp.read()
                return resp.status, dict(resp.headers), self._decode_json(raw)
        except urllib.error.HTTPError as err:
            raw = err.read()
            return err.code, dict(err.headers or {}), self._decode_json(raw)
        except urllib.error.URLError as err:
            raise ConnectionError(f"{method} {url} 不可达：{err.reason}") from err
        except TimeoutError as err:
            raise ConnectionError(f"{method} {url} 超时：{err}") from err

    def request_raw(
        self,
        method: str,
        url: str,
        *,
        body: bytes | None = None,
        headers: dict[str, str] | None = None,
    ) -> tuple[int, dict[str, str], bytes]:
        parsed = urllib.parse.urlsplit(url)
        conn_cls = http.client.HTTPSConnection if parsed.scheme == "https" else http.client.HTTPConnection
        conn = conn_cls(parsed.hostname, parsed.port, timeout=self.timeout)
        try:
            path_with_query = parsed.path + (f"?{parsed.query}" if parsed.query else "")
            conn.request(method, path_with_query, body=body, headers=dict(headers or {}))
            resp = conn.getresponse()
            raw = resp.read()
            header_map = {k.lower(): v for k, v in resp.getheaders()}
            return resp.status, header_map, raw
        except OSError as err:
            raise ConnectionError(f"{method} {url} 不可达：{err}") from err
        finally:
            conn.close()

    @staticmethod
    def _decode_json(raw: bytes) -> Any:
        if not raw:
            return None
        text = raw.decode("utf-8", errors="replace")
        try:
            return json.loads(text)
        except json.JSONDecodeError:
            return text

    # ---------- 断言记录 ----------
    def check(self, name: str, condition: bool, detail: str, expected: str = "", actual: str = "") -> bool:
        self.results.append(Result(name, PASS if condition else FAIL, detail, expected, actual))
        return condition

    def check_envelope(self, name: str, payload: Any) -> bool:
        if not isinstance(payload, dict):
            return self.check(name, False, "响应不是 JSON 对象", "JSON 对象", type(payload).__name__)
        missing = [k for k in ("code", "message", "data", "traceId") if k not in payload]
        if missing:
            return self.check(
                name,
                False,
                f"统一信封缺少字段: {', '.join(missing)}",
                "code/message/data/traceId",
                str(payload)[:200],
            )
        return True

    def login_as(self, account: str, password: str) -> tuple[int, dict[str, Any], str, str]:
        status, _, payload = self.request_json(
            "POST",
            "/api/v1/auth/login",
            body={"account": account, "password": password},
        )
        payload_dict = payload if isinstance(payload, dict) else {}
        data = payload_dict.get("data") or {}
        token = data.get("token") or ""
        user_id = (data.get("user") or {}).get("userId") or ""
        return status, payload_dict, token, user_id

    # ---------- 1. 双前端容器与反代 ----------
    def verify_web_containers(self) -> None:
        if self.skip_web:
            return
        for label, base, deep_path in (
            ("用户端容器", self.web_user_url, "/posts/019ac000-0000-7000-8000-000000000000"),
            ("管理端容器", self.web_admin_url, "/dashboard"),
        ):
            base_clean = base.rstrip("/")
            status_root, headers_root, body_root = self.request_raw("GET", f"{base_clean}/")
            ct_root = headers_root.get("content-type", "")
            cc_root = headers_root.get("cache-control", "")
            self.check(
                f"{label}首页 HTML 与缓存头",
                status_root == 200
                and "text/html" in ct_root
                and b"<div id=\"app\">" in body_root
                and cc_root == "no-cache"
                and self._has_security_headers(headers_root),
                f"GET {base_clean}/",
                "200 + text/html + #app + Cache-Control=no-cache + 安全响应头",
                f"{status_root} + ct={ct_root} + cc={cc_root} + sec={self._format_security_headers(headers_root)}",
            )

            status_spa, headers_spa, _ = self.request_raw("GET", f"{base_clean}{deep_path}")
            ct_spa = headers_spa.get("content-type", "")
            cc_spa = headers_spa.get("cache-control", "")
            self.check(
                f"{label} SPA 深链接回退与缓存头",
                status_spa == 200
                and "text/html" in ct_spa
                and cc_spa == "no-cache"
                and self._has_security_headers(headers_spa),
                f"GET {base_clean}{deep_path}",
                "200 + text/html + Cache-Control=no-cache + 安全响应头",
                f"{status_spa} + ct={ct_spa} + cc={cc_spa}",
            )

            asset_match = re.search(rb'src="(/assets/[^"]+\.js)"', body_root)
            asset_path = asset_match.group(1).decode("ascii") if asset_match else ""
            if asset_path:
                status_asset, headers_asset, body_asset = self.request_raw(
                    "GET",
                    f"{base_clean}{asset_path}",
                    headers={"Accept-Encoding": "gzip"},
                )
                ct_asset = headers_asset.get("content-type", "")
                cc_asset = headers_asset.get("cache-control", "")
                ce_asset = headers_asset.get("content-encoding", "")
                self.check(
                    f"{label}带 hash 静态资源长缓存与 gzip",
                    status_asset == 200
                    and "javascript" in ct_asset
                    and cc_asset == "public, max-age=31536000, immutable"
                    and ce_asset == "gzip"
                    and body_asset[:2] == b"\x1f\x8b"
                    and self._has_security_headers(headers_asset),
                    f"GET {base_clean}{asset_path} (Accept-Encoding: gzip)",
                    "200 + javascript + immutable 长缓存 + gzip + 安全响应头",
                    f"{status_asset} + ct={ct_asset} + cc={cc_asset} + ce={ce_asset} + sec={self._format_security_headers(headers_asset)}",
                )
            else:
                self.check(
                    f"{label}带 hash 静态资源长缓存与 gzip",
                    False,
                    f"{base_clean}/ 首页未匹配到 /assets/*.js 入口脚本",
                    "匹配到 /assets/*.js",
                    "未找到",
                )

            status_missing, headers_missing, _ = self.request_raw(
                "GET", f"{base_clean}/assets/__nonexistent_chunk__.js"
            )
            cc_missing = headers_missing.get("cache-control", "")
            self.check(
                f"{label}缺失静态资源返回 404 不回退 HTML",
                status_missing == 404 and "immutable" not in cc_missing,
                f"GET {base_clean}/assets/__nonexistent_chunk__.js",
                "404 + 无 immutable 缓存头",
                f"{status_missing} + cc={cc_missing}",
            )

            status_api, headers_api, payload_api = self.request_json(
                "GET", "/api/v1/public/health", base_url=base_clean
            )
            headers_api_lower = {k.lower(): v for k, v in headers_api.items()}
            data_api = (payload_api.get("data") or {}) if isinstance(payload_api, dict) else {}
            self.check(
                f"{label} /api 反代健康检查",
                status_api == 200
                and isinstance(payload_api, dict)
                and payload_api.get("code") == 0
                and data_api.get("status") == "UP"
                and not headers_api_lower.get("cache-control")
                and self._has_security_headers(headers_api_lower),
                f"GET {base_clean}/api/v1/public/health",
                "200 + code 0 + status=UP + 安全响应头 + 不注入额外缓存头",
                f"{status_api} + {payload_api} + cc={headers_api_lower.get('cache-control', '')} + sec={self._format_security_headers(headers_api_lower)}",
            )

            status_internal, _, _ = self.request_raw(
                "POST", f"{base_clean}/api/v1/internal/media/jobs/claim"
            )
            self.check(
                f"{label} Nginx 阻断 /api/v1/internal/ 内部路由",
                status_internal == 404,
                f"POST {base_clean}/api/v1/internal/media/jobs/claim",
                "HTTP 404",
                f"HTTP {status_internal}",
            )

    @staticmethod
    def _has_security_headers(headers: dict[str, str]) -> bool:
        return (
            headers.get("x-content-type-options") == "nosniff"
            and headers.get("referrer-policy") == "strict-origin-when-cross-origin"
            and headers.get("content-security-policy") == "frame-ancestors 'none'"
        )

    @staticmethod
    def _format_security_headers(headers: dict[str, str]) -> str:
        return (
            f"xcto={headers.get('x-content-type-options')}, "
            f"rp={headers.get('referrer-policy')}, "
            f"csp={headers.get('content-security-policy')}"
        )

    # ---------- 2. 健康检查与认证边界 ----------
    def verify_health_and_auth(self) -> bool:
        status, headers, payload = self.request_json("GET", "/api/v1/public/health")
        if not self.check_envelope("后端健康检查信封", payload):
            return False
        data = payload.get("data") or {}
        ok = self.check(
            "后端健康检查",
            status == 200 and payload.get("code") == CODE_OK and data.get("status") == "UP",
            "GET /api/v1/public/health",
            "200 + code 0 + status=UP",
            f"{status} + code {payload.get('code')} + status {data.get('status')}",
        )
        trace_header = headers.get("X-Trace-Id") or headers.get("x-trace-id") or ""
        self.check(
            "X-Trace-Id 与响应信封一致",
            bool(trace_header) and trace_header == payload.get("traceId"),
            "对比响应头 X-Trace-Id 与 ApiResponse.traceId",
            str(payload.get("traceId")),
            trace_header,
        )
        if not ok:
            return False

        for label, uname, pwd, attr_tok, attr_id in (
            ("演示主账号登录", self.username, self.password, "yufeng_token", "yufeng_id"),
            ("互关好友账号登录", HAIYAN_USERNAME, DEFAULT_PASSWORD, "haiyan_token", "haiyan_id"),
            ("私密作品作者登录", LINJIAN_USERNAME, DEFAULT_PASSWORD, "linjian_token", "linjian_id"),
            ("冒烟专用账号登录", SMOKE_USERNAME, DEFAULT_PASSWORD, "smoke_token", "smoke_id"),
        ):
            st, pl, tok, uid = self.login_as(uname, pwd)
            setattr(self, attr_tok, tok)
            setattr(self, attr_id, uid)
            if not self.check(
                label,
                st == 200 and pl.get("code") == CODE_OK and bool(tok) and bool(uid),
                f"POST /api/v1/auth/login ({uname})",
                "200 + code 0 + token + userId",
                f"{st} + code {pl.get('code')}（若失败请先运行 make seed）",
            ):
                return False

        st_admin, pl_admin, admin_tok, _ = self.login_as(self.admin_username, self.admin_password)
        self.admin_token = admin_tok
        if not self.check(
            "管理员登录",
            st_admin == 200 and pl_admin.get("code") == CODE_OK and bool(admin_tok),
            f"POST /api/v1/auth/login ({self.admin_username})",
            "200 + code 0 + token",
            f"{st_admin} + code {pl_admin.get('code')}",
        ):
            return False

        st_me, _, pl_me = self.request_json("GET", "/api/v1/auth/me", token=self.yufeng_token)
        me_data = (pl_me.get("data") or {}) if isinstance(pl_me, dict) else {}
        self.check(
            "当前登录用户信息",
            st_me == 200 and isinstance(pl_me, dict) and pl_me.get("code") == CODE_OK and me_data.get("username") == self.username,
            "GET /api/v1/auth/me",
            f"200 + username={self.username}",
            f"{st_me} + username={me_data.get('username')}",
        )

        st_unauth, _, pl_unauth = self.request_json("GET", "/api/v1/auth/me")
        self.check(
            "未登录访问受保护接口被拒",
            st_unauth == 401 and isinstance(pl_unauth, dict) and pl_unauth.get("code") == CODE_UNAUTHORIZED,
            "GET /api/v1/auth/me (无令牌)",
            "401 + code 20001",
            f"{st_unauth} + code {pl_unauth.get('code') if isinstance(pl_unauth, dict) else pl_unauth}",
        )

        st_dup_u, _, pl_dup_u = self.request_json(
            "POST",
            "/api/v1/auth/register",
            body={
                "username": self.username,
                "email": f"smoke-{int(time.time())}@landfall.local",
                "password": "SmokeUser123",
            },
        )
        self.check(
            "重复用户名注册被拒",
            st_dup_u == 400 and isinstance(pl_dup_u, dict) and pl_dup_u.get("code") == CODE_USERNAME_TAKEN,
            "POST /api/v1/auth/register (重复 username)",
            "400 + code 20101",
            f"{st_dup_u} + code {pl_dup_u.get('code') if isinstance(pl_dup_u, dict) else pl_dup_u}",
        )

        st_dup_e, _, pl_dup_e = self.request_json(
            "POST",
            "/api/v1/auth/register",
            body={
                "username": f"smoke_{int(time.time())}",
                "email": DEFAULT_EMAIL,
                "password": "SmokeUser123",
            },
        )
        self.check(
            "重复邮箱注册被拒",
            st_dup_e == 400 and isinstance(pl_dup_e, dict) and pl_dup_e.get("code") == CODE_EMAIL_TAKEN,
            "POST /api/v1/auth/register (重复 email)",
            "400 + code 20102",
            f"{st_dup_e} + code {pl_dup_e.get('code') if isinstance(pl_dup_e, dict) else pl_dup_e}",
        )

        st_bad, _, pl_bad = self.request_json(
            "POST",
            "/api/v1/auth/register",
            body={"username": "ab", "email": "bad-email", "password": "123"},
        )
        self.check(
            "非法注册参数被拒",
            st_bad == 400 and isinstance(pl_bad, dict) and pl_bad.get("code") == CODE_BAD_REQUEST,
            "POST /api/v1/auth/register (非法参数)",
            "400 + code 10400",
            f"{st_bad} + code {pl_bad.get('code') if isinstance(pl_bad, dict) else pl_bad}",
        )

        st_wp, _, pl_wp = self.request_json(
            "POST",
            "/api/v1/auth/login",
            body={"account": self.username, "password": "definitely-wrong-password"},
        )
        self.check(
            "错误密码登录被拒",
            st_wp == 400 and isinstance(pl_wp, dict) and pl_wp.get("code") == CODE_INVALID_CREDENTIALS,
            "POST /api/v1/auth/login (错误密码)",
            "400 + code 20103",
            f"{st_wp} + code {pl_wp.get('code') if isinstance(pl_wp, dict) else pl_wp}",
        )

        st_adm, _, pl_adm = self.request_json("GET", "/api/v1/admin/stats/overview", token=self.yufeng_token)
        self.check(
            "普通用户访问管理后台被拒",
            st_adm == 403 and isinstance(pl_adm, dict) and pl_adm.get("code") == CODE_ADMIN_ACCESS_DENIED,
            "GET /api/v1/admin/stats/overview (普通用户令牌)",
            "403 + code 20007",
            f"{st_adm} + code {pl_adm.get('code') if isinstance(pl_adm, dict) else pl_adm}",
        )
        return True

    # ---------- 3. 公开主页与关注幂等（自还原） ----------
    def verify_profile_and_follow(self) -> None:
        st_prof, _, pl_prof = self.request_json(
            "GET", f"/api/v1/public/users/{self.linjian_id}/profile", token=self.yufeng_token
        )
        prof = (pl_prof.get("data") or {}) if isinstance(pl_prof, dict) else {}
        initially_following = bool(prof.get("following"))
        self.check(
            "公开个人主页读取",
            st_prof == 200 and prof.get("userId") == self.linjian_id,
            f"GET /api/v1/public/users/{self.linjian_id}/profile",
            f"200 + userId={self.linjian_id}",
            f"{st_prof} + userId={prof.get('userId')}",
        )

        for suffix, label in (("/followers", "粉丝列表分页"), ("/following", "关注列表分页")):
            st_list, _, pl_list = self.request_json(
                "GET", f"/api/v1/public/users/{self.yufeng_id}{suffix}?page=1&pageSize=10"
            )
            items = ((pl_list.get("data") or {}).get("items")) if isinstance(pl_list, dict) else None
            self.check(
                label,
                st_list == 200 and isinstance(items, list) and len(items) >= 1,
                f"GET /api/v1/public/users/{self.yufeng_id}{suffix}",
                "200 + 非空列表",
                f"{st_list} + count={len(items) if isinstance(items, list) else 'N/A'}",
            )

        try:
            st_un, _, pl_un = self.request_json(
                "DELETE", f"/api/v1/users/{self.linjian_id}/follow", token=self.yufeng_token
            )
            un_data = (pl_un.get("data") or {}) if isinstance(pl_un, dict) else {}
            self.check(
                "取消关注幂等",
                st_un == 200 and un_data.get("following") is False,
                f"DELETE /api/v1/users/{self.linjian_id}/follow",
                "200 + following=false",
                f"{st_un} + following={un_data.get('following')}",
            )

            st_f1, _, pl_f1 = self.request_json(
                "POST", f"/api/v1/users/{self.linjian_id}/follow", token=self.yufeng_token
            )
            st_f2, _, pl_f2 = self.request_json(
                "POST", f"/api/v1/users/{self.linjian_id}/follow", token=self.yufeng_token
            )
            d1 = (pl_f1.get("data") or {}) if isinstance(pl_f1, dict) else {}
            d2 = (pl_f2.get("data") or {}) if isinstance(pl_f2, dict) else {}
            self.check(
                "关注写入幂等",
                st_f1 == 200 and st_f2 == 200 and d1.get("following") is True and d2.get("following") is True,
                f"POST /api/v1/users/{self.linjian_id}/follow 连续两次",
                "两次均 200 + following=true",
                f"({st_f1}, {d1.get('following')}) / ({st_f2}, {d2.get('following')})",
            )
        finally:
            restore_method = "POST" if initially_following else "DELETE"
            self.request_json(restore_method, f"/api/v1/users/{self.linjian_id}/follow", token=self.yufeng_token)

    # ---------- 4. 发现流、四档排序、组合检索与可见性隔离 ----------
    def verify_feed_search_and_visibility(self) -> None:
        st_feed, _, pl_feed = self.request_json("GET", "/api/v1/public/posts?page=1&pageSize=25")
        items = ((pl_feed.get("data") or {}).get("items") or []) if isinstance(pl_feed, dict) else []
        self.check(
            "发现流首页",
            st_feed == 200 and len(items) >= 18,
            "GET /api/v1/public/posts?page=1&pageSize=25",
            "200 + 至少 18 篇公开作品",
            f"{st_feed} + {len(items)} 篇",
        )
        created_list = [item.get("createdAt") or "" for item in items]
        self.check(
            "发现流默认按最新时间倒序",
            len(created_list) >= 2 and created_list == sorted(created_list, reverse=True),
            "createdAt 降序校验",
            "createdAt 非递增序列",
            str(created_list[:3]),
        )

        for item in items:
            title = item.get("title") or ""
            if "第一次去青岛" in title:
                self.qingdao_post_id = item["postId"]
            elif "周末露营的三张照片" in title:
                self.trio_post_id = item["postId"]
            elif "短片：海边的日落" in title:
                self.video_post_id = item["postId"]
            for tag in item.get("tags") or []:
                if tag.get("name") == "旅行":
                    self.travel_tag_id = tag["tagId"]

        self.check(
            "定位种子代表性作品（单图/多图/视频/标签）",
            all([self.qingdao_post_id, self.trio_post_id, self.video_post_id, self.travel_tag_id]),
            "匹配青岛单图、露营三图、日落短视频及“旅行”标签",
            "四项 ID 均非空",
            f"qingdao={bool(self.qingdao_post_id)}, trio={bool(self.trio_post_id)}, video={bool(self.video_post_id)}, tag={bool(self.travel_tag_id)}",
        )

        # HOT / TOP_RATED / RECOMMEND 排序校验
        st_hot, _, pl_hot = self.request_json("GET", "/api/v1/public/posts?page=1&pageSize=5&sort=HOT")
        hot_items = ((pl_hot.get("data") or {}).get("items") or []) if isinstance(pl_hot, dict) else []
        hot_scores = [
            int((it.get("stats") or {}).get("likeCount") or 0) * 3
            + int((it.get("stats") or {}).get("collectCount") or 0) * 4
            + int((it.get("stats") or {}).get("commentCount") or 0) * 2
            for it in hot_items
        ]
        self.check(
            "HOT 排序按综合互动热度分倒序",
            st_hot == 200 and len(hot_items) >= 3 and hot_scores == sorted(hot_scores, reverse=True) and hot_scores[0] > 0,
            "GET /api/v1/public/posts?sort=HOT (3*like + 4*collect + 2*comment)",
            "200 + 热度分降序且首项 > 0",
            f"{st_hot} + scores={hot_scores}",
        )

        st_top, _, pl_top = self.request_json("GET", "/api/v1/public/posts?page=1&pageSize=10&sort=TOP_RATED")
        top_items = ((pl_top.get("data") or {}).get("items") or []) if isinstance(pl_top, dict) else []
        top_counts = [int(((it.get("stats") or {}).get("ratingCount") or 0)) for it in top_items]
        self.check(
            "TOP_RATED 排序门槛生效（ratingCount >= 3）",
            st_top == 200 and len(top_items) >= 3 and all(cnt >= 3 for cnt in top_counts),
            "GET /api/v1/public/posts?sort=TOP_RATED",
            "200 + 非空且每项 ratingCount >= 3",
            f"{st_top} + ratingCounts={top_counts}",
        )

        st_rec, _, pl_rec = self.request_json(
            "GET", "/api/v1/public/posts?page=1&pageSize=5&sort=RECOMMEND", token=self.yufeng_token
        )
        rec_items = ((pl_rec.get("data") or {}).get("items") or []) if isinstance(pl_rec, dict) else []
        self.check(
            "RECOMMEND 个性化推荐排序",
            st_rec == 200 and len(rec_items) >= 3,
            "GET /api/v1/public/posts?sort=RECOMMEND",
            "200 + 返回推荐作品列表",
            f"{st_rec} + {len(rec_items)} 篇",
        )

        # 公开热门标签：游客可访问，字段完整，且只统计已发布公开作品
        st_tags, _, pl_tags = self.request_json("GET", "/api/v1/public/tags?limit=50")
        tag_items = (pl_tags.get("data") or []) if isinstance(pl_tags, dict) else []
        tags_shape_ok = isinstance(tag_items, list) and all(
            isinstance(it.get("tagId"), str)
            and isinstance(it.get("name"), str)
            and isinstance(it.get("postCount"), int)
            for it in tag_items
        )
        self.check(
            "公开热门标签接口",
            st_tags == 200 and tags_shape_ok and len(tag_items) >= 1,
            "GET /api/v1/public/tags?limit=50",
            "200 + 至少 1 个标签且字段完整",
            f"{st_tags} + {len(tag_items)} 个",
        )
        travel_tag = next(
            (it for it in tag_items if it.get("tagId") == self.travel_tag_id), None
        ) if isinstance(tag_items, list) else None
        self.check(
            "热门标签只统计已发布公开作品",
            travel_tag is not None and int(travel_tag.get("postCount", 0)) >= 1,
            "公开作品关联的标签应出现在热门标签里且计数 >= 1",
            "travel 标签在列表中",
            str(travel_tag),
        )

        tag_ids_by_name = {
            it.get("name"): it.get("tagId")
            for it in (tag_items if isinstance(tag_items, list) else [])
            if isinstance(it, dict)
        }
        cross_tag_ids = [
            tag_ids_by_name.get(name) for name in ("旅行", "摄影", "城市漫游")
        ]
        if all(cross_tag_ids):
            st_cross, _, pl_cross = self.request_json(
                "GET",
                "/api/v1/public/posts/search?tagIds="
                + ",".join(cross_tag_ids)
                + "&page=1&pageSize=20",
            )
            cross_items = (
                ((pl_cross.get("data") or {}).get("items") or [])
                if isinstance(pl_cross, dict)
                else []
            )
            all_have_tags = bool(cross_items) and all(
                all(
                    any(
                        tag.get("tagId") == required
                        for tag in (item.get("tags") or [])
                        if isinstance(tag, dict)
                    )
                    for required in cross_tag_ids
                )
                for item in cross_items
            )
            self.check(
                "多标签 AND 检索命中交叉作品",
                st_cross == 200 and all_have_tags,
                "GET /api/v1/public/posts/search?tagIds=旅行,摄影,城市漫游",
                "200 + 结果均同时包含三个标签",
                f"{st_cross} + count={len(cross_items)} + tags={cross_tag_ids}",
            )
        else:
            self.check(
                "多标签 AND 检索命中交叉作品",
                False,
                "GET /api/v1/public/posts/search (tagIds)",
                "旅行/摄影/城市漫游标签均存在",
                str(cross_tag_ids),
            )

        # 搜索：关键词 + 标签 + 内容类型 + from/to 日期过滤真生效验证
        kw = urllib.parse.quote("海")
        today_year = time.strftime("%Y")
        st_s1, _, pl_s1 = self.request_json(
            "GET",
            f"/api/v1/public/posts/search?keyword={kw}&tagIds={self.travel_tag_id}"
            f"&contentType=IMAGE&from={today_year}-01-01&to={today_year}-12-31&page=1&pageSize=10",
        )
        s1_items = ((pl_s1.get("data") or {}).get("items") or []) if isinstance(pl_s1, dict) else []
        self.check(
            "多维组合检索命中",
            st_s1 == 200 and len(s1_items) >= 1 and all(it.get("contentType") == "IMAGE" for it in s1_items),
            "GET /api/v1/public/posts/search (keyword + tagIds + contentType + from/to)",
            "200 + 命中至少 1 篇 IMAGE 作品",
            f"{st_s1} + {len(s1_items)} 篇",
        )

        st_s2, _, pl_s2 = self.request_json(
            "GET",
            f"/api/v1/public/posts/search?keyword={kw}&from=2099-01-01&to=2099-12-31&page=1&pageSize=10",
        )
        s2_items = ((pl_s2.get("data") or {}).get("items") or []) if isinstance(pl_s2, dict) else []
        self.check(
            "检索日期区间边界生效",
            st_s2 == 200 and len(s2_items) == 0,
            "GET /api/v1/public/posts/search?from=2099-01-01&to=2099-12-31",
            "200 + 0 篇命中",
            f"{st_s2} + {len(s2_items)} 篇",
        )

        # 我的作品 / 关注流 / FRIENDS 与 PRIVATE 可见性矩阵
        st_mine_y, _, pl_mine_y = self.request_json(
            "GET", "/api/v1/posts/mine?page=1&pageSize=20", token=self.yufeng_token
        )
        y_mine = ((pl_mine_y.get("data") or {}).get("items") or []) if isinstance(pl_mine_y, dict) else []
        friends_item = next((it for it in y_mine if it.get("visibility") == "FRIENDS"), None)
        self.friends_post_id = (friends_item or {}).get("postId") or ""

        st_mine_l, _, pl_mine_l = self.request_json(
            "GET", "/api/v1/posts/mine?page=1&pageSize=20", token=self.linjian_token
        )
        l_mine = ((pl_mine_l.get("data") or {}).get("items") or []) if isinstance(pl_mine_l, dict) else []
        private_item = next((it for it in l_mine if it.get("visibility") == "PRIVATE"), None)
        self.private_post_id = (private_item or {}).get("postId") or ""

        self.check(
            "我的作品列表含 FRIENDS / PRIVATE 作品",
            st_mine_y == 200 and st_mine_l == 200 and bool(self.friends_post_id) and bool(self.private_post_id),
            "GET /api/v1/posts/mine (屿风 & 林间)",
            "定位 FRIENDS 与 PRIVATE 作品 ID",
            f"friends={bool(self.friends_post_id)}, private={bool(self.private_post_id)}",
        )

        st_flw, _, pl_flw = self.request_json(
            "GET", "/api/v1/posts/following?page=1&pageSize=20", token=self.haiyan_token
        )
        flw_ids = {
            it.get("postId")
            for it in (((pl_flw.get("data") or {}).get("items") or []) if isinstance(pl_flw, dict) else [])
        }
        self.check(
            "互关好友在关注流可见 FRIENDS 作品",
            st_flw == 200 and self.friends_post_id in flw_ids,
            "GET /api/v1/posts/following (海盐查看屿风 FRIENDS 作品)",
            "200 + 包含 FRIENDS 作品",
            f"{st_flw} + in_following={self.friends_post_id in flw_ids}",
        )

        st_fr_ok, _, _ = self.request_json(
            "GET", f"/api/v1/public/posts/{self.friends_post_id}", token=self.haiyan_token
        )
        st_fr_deny_guest, _, pl_fr_guest = self.request_json(
            "GET", f"/api/v1/public/posts/{self.friends_post_id}"
        )
        st_fr_deny_oneway, _, pl_fr_oneway = self.request_json(
            "GET", f"/api/v1/public/posts/{self.friends_post_id}", token=self.linjian_token
        )
        self.check(
            "FRIENDS 作品对互关可见、对游客及单向关注返回 404/30001",
            st_fr_ok == 200
            and st_fr_deny_guest == 404
            and isinstance(pl_fr_guest, dict)
            and pl_fr_guest.get("code") == CODE_POST_NOT_FOUND
            and st_fr_deny_oneway == 404
            and isinstance(pl_fr_oneway, dict)
            and pl_fr_oneway.get("code") == CODE_POST_NOT_FOUND,
            f"GET /api/v1/public/posts/{self.friends_post_id}",
            "互关=200，游客=404/30001，单向=404/30001",
            f"mutual={st_fr_ok}, guest={st_fr_deny_guest}, oneway={st_fr_deny_oneway}",
        )

        st_priv_author, _, _ = self.request_json(
            "GET", f"/api/v1/public/posts/{self.private_post_id}", token=self.linjian_token
        )
        st_priv_other, _, pl_priv_other = self.request_json(
            "GET", f"/api/v1/public/posts/{self.private_post_id}", token=self.yufeng_token
        )
        st_priv_admin_td, _, pl_priv_admin_td = self.request_json(
            "POST", f"/api/v1/admin/posts/{self.private_post_id}/takedown", token=self.admin_token
        )
        self.check(
            "PRIVATE 私密作品仅作者可见且与管理后台完全隔离",
            st_priv_author == 200
            and st_priv_other == 404
            and isinstance(pl_priv_other, dict)
            and pl_priv_other.get("code") == CODE_POST_NOT_FOUND
            and st_priv_admin_td == 404
            and isinstance(pl_priv_admin_td, dict)
            and pl_priv_admin_td.get("code") == CODE_POST_NOT_FOUND,
            f"作者读取 vs 他人读取 vs 后台下架 PRIVATE ({self.private_post_id})",
            "作者=200，他人=404/30001，管理员下架=404/30001",
            f"author={st_priv_author}, other={st_priv_other}, admin_takedown={st_priv_admin_td}",
        )

    # ---------- 5. 对象存储预签名直读、Range 分片与两步预签名直传闭环 ----------
    def verify_object_storage_media(self) -> None:
        # 5.1 多图作品顺序与图片预签名直读（不带 Bearer Token）
        st_trio, _, pl_trio = self.request_json("GET", f"/api/v1/public/posts/{self.trio_post_id}")
        trio_media = ((pl_trio.get("data") or {}).get("media") or []) if isinstance(pl_trio, dict) else []
        self.check(
            "多图作品详情返回 3 张有序媒体",
            st_trio == 200 and len(trio_media) == 3,
            f"GET /api/v1/public/posts/{self.trio_post_id}",
            "200 + len(media) == 3",
            f"{st_trio} + len(media)={len(trio_media)}",
        )
        if trio_media:
            img_url = trio_media[0].get("rawUrl") or ""
            st_img, hdr_img, raw_img = self.request_raw("GET", img_url)
            ct_img = hdr_img.get("content-type", "")
            self.check(
                "对象存储图片预签名直读",
                st_img == 200 and ct_img.startswith("image/jpeg") and raw_img[:3] == b"\xff\xd8\xff",
                "GET 预签名图片 rawUrl（无业务鉴权头）",
                "200 + image/jpeg + JPEG FF D8 FF 魔数",
                f"{st_img} + {ct_img} + head={raw_img[:3]!r}",
            )

        # 5.2 短视频：worker 转码后走签名 HLS；未运行 worker 时回退预签名 Range 206
        if self.require_hls:
            for _ in range(60):
                st_vid, _, pl_vid = self.request_json("GET", f"/api/v1/public/posts/{self.video_post_id}")
                vid_media = ((pl_vid.get("data") or {}).get("media") or []) if isinstance(pl_vid, dict) else []
                if vid_media and vid_media[0].get("playMode") == "HLS":
                    break
                time.sleep(2)
        else:
            st_vid, _, pl_vid = self.request_json("GET", f"/api/v1/public/posts/{self.video_post_id}")
            vid_media = ((pl_vid.get("data") or {}).get("media") or []) if isinstance(pl_vid, dict) else []

        mode = vid_media[0].get("playMode") if vid_media else None
        if self.require_hls:
            self.check(
                "worker 已将短视频转码为 HLS",
                mode == "HLS",
                "轮询详情 ≤120s",
                "playMode=HLS",
                f"playMode={mode}",
            )
        else:
            self.check(
                "未启用 worker 时短视频保持 RANGE 可播",
                mode == "RANGE",
                "未启动 media-worker profile 的详情读取",
                "playMode=RANGE",
                f"playMode={mode}",
            )
        if self.check(
            "短视频作品详情含可播放媒体与封面",
            st_vid == 200 and len(vid_media) == 1 and mode in ("RANGE", "HLS") and bool(vid_media[0].get("coverUrl")),
            f"GET /api/v1/public/posts/{self.video_post_id}",
            "200 + playMode ∈ {RANGE, HLS} + coverUrl 非空",
            f"{st_vid} + playMode={mode}",
        ):
            cover_url = vid_media[0]["coverUrl"]

            st_cov, hdr_cov, raw_cov = self.request_raw("GET", cover_url)
            self.check(
                "短视频派生封面预签名直读",
                st_cov == 200 and hdr_cov.get("content-type", "").startswith("image/jpeg") and raw_cov[:3] == b"\xff\xd8\xff",
                "GET 视频派生封面 coverUrl",
                "200 + image/jpeg",
                f"{st_cov} + {hdr_cov.get('content-type')}",
            )

            if mode == "HLS":
                hls_url = vid_media[0].get("hlsUrl") or ""
                playlist_url = hls_url if hls_url.startswith("http") else self.base_url + hls_url
                st_pl, hdr_pl, raw_pl = self.request_raw("GET", playlist_url)
                playlist = raw_pl.decode("utf-8", "replace")
                segment_uri = next((line for line in playlist.splitlines() if line and not line.startswith("#")), "")
                self.check(
                    "HLS 签名播放列表可读且切片已改写为预签名地址",
                    st_pl == 200
                    and "mpegurl" in hdr_pl.get("content-type", "")
                    and playlist.startswith("#EXTM3U")
                    and "X-Amz-Signature" in segment_uri,
                    f"GET {hls_url[:80]}",
                    "200 + mpegurl + #EXTM3U + 切片含 X-Amz-Signature",
                    f"{st_pl} + {hdr_pl.get('content-type')} + uri={segment_uri[:60]}",
                )
                if segment_uri:
                    st_seg, hdr_seg, raw_seg = self.request_raw("GET", segment_uri)
                    self.check(
                        "HLS 切片分片可直读",
                        st_seg == 200 and len(raw_seg) > 0 and hdr_seg.get("content-type", "").startswith("video/"),
                        "GET m3u8 内切片 URI",
                        "200 + 非空 + video/*",
                        f"{st_seg} + {len(raw_seg)}B + {hdr_seg.get('content-type')}",
                    )
            else:
                video_url = vid_media[0]["rawUrl"]
                expected_prefix = (SEED_DIR / "videos" / "demo-01.mp4").read_bytes()[:1024]
                st_rng, hdr_rng, raw_rng = self.request_raw(
                    "GET", video_url, headers={"Range": "bytes=0-1023"}
                )
                content_range = hdr_rng.get("content-range", "")
                self.check(
                    "短视频预签名 HTTP Range 206 字节精确对齐",
                    st_rng == 206
                    and content_range.startswith("bytes 0-1023/")
                    and len(raw_rng) == 1024
                    and raw_rng == expected_prefix,
                    "GET 视频 rawUrl (Range: bytes=0-1023)",
                    "206 + bytes 0-1023/* + 1024B 与源文件一致",
                    f"{st_rng} + {content_range} + len={len(raw_rng)}",
                )

                st_416, _, _ = self.request_raw(
                    "GET", video_url, headers={"Range": "bytes=999999999-1000000000"}
                )
                self.check(
                    "短视频越界 Range 返回 416",
                    st_416 == 416,
                    "GET 视频 rawUrl (Range: bytes=999999999-1000000000)",
                    "HTTP 416",
                    f"HTTP {st_416}",
                )
        # 5.3 两步预签名直传 + complete 幂等重放 + 发帖绑定 + 编辑 + finally 软删清理
        sample_img = (SEED_DIR / "images" / "post-01.jpg").read_bytes()
        sha256_hex = hashlib.sha256(sample_img).hexdigest()
        created_post_id = ""
        try:
            st_up, _, pl_up = self.request_json(
                "POST",
                "/api/v1/media/uploads",
                body={
                    "fileName": "smoke-upload.jpg",
                    "contentType": "image/jpeg",
                    "sizeBytes": len(sample_img),
                    "sha256": sha256_hex,
                },
                token=self.smoke_token,
            )
            up_data = (pl_up.get("data") or {}) if isinstance(pl_up, dict) else {}
            session_id = up_data.get("sessionId") or ""
            orig_target = up_data.get("originalUpload") or {}
            if self.check(
                "申请媒体两步预签名上传会话授权",
                st_up == 200 and bool(session_id) and bool(orig_target.get("url")),
                "POST /api/v1/media/uploads",
                "200 + sessionId + originalUpload.url",
                f"{st_up} + sessionId={session_id}",
            ):
                st_put, _, _ = self.request_raw(
                    orig_target.get("method", "PUT"),
                    orig_target["url"],
                    body=sample_img,
                    headers=orig_target.get("headers") or {},
                )
                self.check(
                    "客户端携带签名头直传对象存储",
                    st_put in (200, 201, 204),
                    "PUT 预签名 URL (含 Content-Type 与 SHA-256 校验头)",
                    "HTTP 200",
                    f"HTTP {st_put}",
                )

                st_c1, _, pl_c1 = self.request_json(
                    "POST",
                    f"/api/v1/media/uploads/{session_id}/complete",
                    body={"derivedUploaded": False, "width": 800, "height": 1067},
                    token=self.smoke_token,
                )
                st_c2, _, pl_c2 = self.request_json(
                    "POST",
                    f"/api/v1/media/uploads/{session_id}/complete",
                    body={"derivedUploaded": False, "width": 800, "height": 1067},
                    token=self.smoke_token,
                )
                c1_asset_id = ((pl_c1.get("data") or {}).get("assetId") or "") if isinstance(pl_c1, dict) else ""
                c2_asset_id = ((pl_c2.get("data") or {}).get("assetId") or "") if isinstance(pl_c2, dict) else ""
                asset_id = c1_asset_id
                self.check(
                    "媒体直传完成魔数核验与重放幂等",
                    st_c1 == 200
                    and st_c2 == 200
                    and isinstance(pl_c1, dict)
                    and pl_c1.get("code") == CODE_OK
                    and isinstance(pl_c2, dict)
                    and pl_c2.get("code") == CODE_OK
                    and bool(c1_asset_id)
                    and c1_asset_id == c2_asset_id
                    and c1_asset_id != session_id,
                    f"POST /api/v1/media/uploads/{session_id}/complete 连续两次",
                    "两次均 200 + code 0 + 返回相同正式 assetId",
                    f"{st_c1}/{st_c2} assetId={c1_asset_id}/{c2_asset_id}",
                )

                st_pub, _, pl_pub = self.request_json(
                    "POST",
                    "/api/v1/posts",
                    body={
                        "title": "冒烟直传图文作品",
                        "content": "验证预签名直传绑定、编辑与软删自清理。",
                        "visibility": "PUBLIC",
                        "tagNames": ["旅行"],
                        "assetIds": [asset_id],
                    },
                    token=self.smoke_token,
                )
                created_post_id = ((pl_pub.get("data") or {}).get("postId") or "") if isinstance(pl_pub, dict) else ""
                self.check(
                    "绑定直传素材发布图文作品",
                    st_pub == 200 and bool(created_post_id),
                    "POST /api/v1/posts (含 assetIds)",
                    "200 + postId",
                    f"{st_pub} + postId={created_post_id}",
                )

                if created_post_id:
                    st_ed, _, pl_ed = self.request_json(
                        "PUT",
                        f"/api/v1/posts/{created_post_id}",
                        body={
                            "title": "冒烟直传图文作品（已编辑）",
                            "content": "编辑后正文同步更新。",
                            "visibility": "PUBLIC",
                            "tagNames": ["旅行"],
                            "assetIds": [asset_id],
                        },
                        token=self.smoke_token,
                    )
                    self.check(
                        "编辑已发布作品",
                        st_ed == 200 and isinstance(pl_ed, dict) and pl_ed.get("code") == CODE_OK,
                        f"PUT /api/v1/posts/{created_post_id}",
                        "200 + code 0",
                        f"{st_ed} + code {pl_ed.get('code') if isinstance(pl_ed, dict) else pl_ed}",
                    )
        finally:
            if created_post_id:
                st_del, _, _ = self.request_json(
                    "DELETE", f"/api/v1/posts/{created_post_id}", token=self.smoke_token
                )
                st_after, _, pl_after = self.request_json("GET", f"/api/v1/public/posts/{created_post_id}")
                self.check(
                    "软删临时作品后对外隐藏（404/30001）",
                    st_del == 200
                    and st_after == 404
                    and isinstance(pl_after, dict)
                    and pl_after.get("code") == CODE_POST_NOT_FOUND,
                    f"DELETE & GET /api/v1/public/posts/{created_post_id}",
                    "DELETE=200 且再读返 404/30001",
                    f"del={st_del}, get={st_after}",
                )

    # ---------- 6. 点赞、收藏、评分、两级评论与阿瓦隆影子隐藏 ----------
    def verify_interactions_and_avalon(self) -> None:
        target_post = self.qingdao_post_id
        created_comment_ids: list[str] = []
        rated_incomplete = False
        try:
            # 点赞幂等与取消
            st_l1, _, pl_l1 = self.request_json(
                "POST", f"/api/v1/posts/{target_post}/likes", token=self.smoke_token
            )
            st_l2, _, pl_l2 = self.request_json(
                "POST", f"/api/v1/posts/{target_post}/likes", token=self.smoke_token
            )
            c1 = ((pl_l1.get("data") or {}).get("likeCount")) if isinstance(pl_l1, dict) else -1
            c2 = ((pl_l2.get("data") or {}).get("likeCount")) if isinstance(pl_l2, dict) else -2
            st_lu, _, _ = self.request_json(
                "DELETE", f"/api/v1/posts/{target_post}/likes", token=self.smoke_token
            )
            self.check(
                "点赞幂等与取消点赞",
                st_l1 == 200 and st_l2 == 200 and c1 == c2 and st_lu == 200,
                f"POST x2 & DELETE /api/v1/posts/{target_post}/likes",
                "重复点赞计数不叠加，取消返回 200",
                f"c1={c1}, c2={c2}, unlike={st_lu}",
            )

            # 收藏、我的收藏列表与取消收藏
            st_col, _, _ = self.request_json(
                "POST", f"/api/v1/posts/{target_post}/collects", token=self.smoke_token
            )
            st_mycol, _, pl_mycol = self.request_json(
                "GET", "/api/v1/me/collections?page=1&pageSize=10", token=self.smoke_token
            )
            col_items = ((pl_mycol.get("data") or {}).get("items") or []) if isinstance(pl_mycol, dict) else []
            st_uncol, _, _ = self.request_json(
                "DELETE", f"/api/v1/posts/{target_post}/collects", token=self.smoke_token
            )
            self.check(
                "收藏写入、我的收藏列表与取消收藏",
                st_col == 200
                and st_mycol == 200
                and any(it.get("postId") == target_post and it.get("available") is True for it in col_items)
                and st_uncol == 200,
                "POST /collects -> GET /api/v1/me/collections -> DELETE /collects",
                "收藏列表命中且 available=true，取消成功",
                f"col={st_col}, list={st_mycol}, uncol={st_uncol}",
            )

            # 作者自评拦截 (40001) 与他人评分改分
            st_self_rate, _, pl_self_rate = self.request_json(
                "PUT",
                f"/api/v1/posts/{target_post}/rating",
                body={"score": 5},
                token=self.yufeng_token,
            )
            self.check(
                "作者禁止给本人作品评分（40001）",
                st_self_rate == 400
                and isinstance(pl_self_rate, dict)
                and pl_self_rate.get("code") == CODE_CANNOT_RATE_OWN_POST,
                f"PUT /api/v1/posts/{target_post}/rating (作者本人)",
                "400 + code 40001",
                f"{st_self_rate} + code {pl_self_rate.get('code') if isinstance(pl_self_rate, dict) else pl_self_rate}",
            )

            st_r1, _, pl_r1 = self.request_json(
                "PUT",
                f"/api/v1/posts/{target_post}/rating",
                body={"score": 4},
                token=self.smoke_token,
            )
            rated_incomplete = st_r1 == 200
            st_r2, _, pl_r2 = self.request_json(
                "PUT",
                f"/api/v1/posts/{target_post}/rating",
                body={"score": 5},
                token=self.smoke_token,
            )
            if st_r2 == 200:
                rated_incomplete = False
            d_r1 = (pl_r1.get("data") or {}) if isinstance(pl_r1, dict) else {}
            d_r2 = (pl_r2.get("data") or {}) if isinstance(pl_r2, dict) else {}
            rc1 = d_r1.get("count")
            rc2 = d_r2.get("count")
            self.check(
                "用户评分与改分不重复累加人数",
                st_r1 == 200
                and st_r2 == 200
                and isinstance(rc2, int)
                and rc1 == rc2
                and rc2 >= 4
                and d_r2.get("myScore") == 5,
                f"PUT /api/v1/posts/{target_post}/rating (4 -> 5)",
                "两次 200 且 count 恒定、myScore=5",
                f"rc1={rc1}, rc2={rc2}, myScore={d_r2.get('myScore')}",
            )

            # 高危敏感词发帖硬拦截 (30004)
            st_high, _, pl_high = self.request_json(
                "POST",
                "/api/v1/posts",
                body={"title": HIGH_SENSITIVE_WORD, "content": "命中高危词应直接拒绝。", "visibility": "PUBLIC"},
                token=self.smoke_token,
            )
            self.check(
                "高危敏感词发帖硬拦截（30004）",
                st_high == 400 and isinstance(pl_high, dict) and pl_high.get("code") == CODE_SENSITIVE_WORD,
                "POST /api/v1/posts (含高危敏感词)",
                "400 + code 30004",
                f"{st_high} + code {pl_high.get('code') if isinstance(pl_high, dict) else pl_high}",
            )

            # 阿瓦隆评论影子隐藏：发评人本人与后台可见，游客不可见，且公开 commentCount 不变
            _, _, pl_before = self.request_json("GET", f"/api/v1/public/posts/{target_post}")
            count_before = int((((pl_before.get("data") or {}).get("stats") or {}).get("commentCount") or 0))

            st_sh, _, pl_sh = self.request_json(
                "POST",
                f"/api/v1/posts/{target_post}/comments",
                body={"content": f"冒烟测试命中{NORMAL_SENSITIVE_WORD}的影子隐藏评论"},
                token=self.smoke_token,
            )
            sh_id = ((pl_sh.get("data") or {}).get("commentId") or "") if isinstance(pl_sh, dict) else ""
            if sh_id:
                created_comment_ids.append(sh_id)

            _, _, pl_after = self.request_json("GET", f"/api/v1/public/posts/{target_post}")
            count_after = int((((pl_after.get("data") or {}).get("stats") or {}).get("commentCount") or 0))

            _, _, pl_cm_self = self.request_json(
                "GET",
                f"/api/v1/public/posts/{target_post}/comments?page=1&pageSize=20",
                token=self.smoke_token,
            )
            self_ids = {
                it.get("commentId")
                for it in (((pl_cm_self.get("data") or {}).get("items") or []) if isinstance(pl_cm_self, dict) else [])
            }

            _, _, pl_cm_guest = self.request_json(
                "GET", f"/api/v1/public/posts/{target_post}/comments?page=1&pageSize=20"
            )
            guest_ids = {
                it.get("commentId")
                for it in (((pl_cm_guest.get("data") or {}).get("items") or []) if isinstance(pl_cm_guest, dict) else [])
            }

            _, _, pl_cm_admin = self.request_json(
                "GET",
                f"/api/v1/admin/comments?postId={target_post}&status=SHADOW_HIDDEN&page=1&pageSize=20",
                token=self.admin_token,
            )
            admin_sh_ids = {
                it.get("commentId")
                for it in (((pl_cm_admin.get("data") or {}).get("items") or []) if isinstance(pl_cm_admin, dict) else [])
            }

            self.check(
                "阿瓦隆评论影子隐藏（本人与后台可见、他人不可见、公开计数不增）",
                st_sh == 200
                and bool(sh_id)
                and sh_id in self_ids
                and sh_id not in guest_ids
                and sh_id in admin_sh_ids
                and count_after == count_before,
                f"POST 含一般敏感词评论 ({sh_id})",
                "200 + 本人/后台可见 + 游客不可见 + commentCount 不变",
                f"self={sh_id in self_ids}, guest={sh_id in guest_ids}, admin={sh_id in admin_sh_ids}, count={count_before}->{count_after}",
            )

            # 评论点赞、最热排序、举报与后台 reportedOnly（临时评论在 finally 删除）
            st_cm, _, pl_cm = self.request_json(
                "POST",
                f"/api/v1/posts/{target_post}/comments",
                body={"content": "冒烟测试评论：点赞、最热排序与举报。"},
                token=self.smoke_token,
            )
            temp_comment_id = (
                ((pl_cm.get("data") or {}).get("commentId") or "")
                if isinstance(pl_cm, dict)
                else ""
            )
            if temp_comment_id:
                created_comment_ids.append(temp_comment_id)
            st_lk1, _, pl_lk1 = self.request_json(
                "POST", f"/api/v1/comments/{temp_comment_id}/likes", token=self.yufeng_token
            )
            st_lk2, _, pl_lk2 = self.request_json(
                "POST", f"/api/v1/comments/{temp_comment_id}/likes", token=self.yufeng_token
            )
            st_ulk, _, pl_ulk = self.request_json(
                "DELETE", f"/api/v1/comments/{temp_comment_id}/likes", token=self.yufeng_token
            )
            st_lk3, _, pl_lk3 = self.request_json(
                "POST", f"/api/v1/comments/{temp_comment_id}/likes", token=self.yufeng_token
            )
            like1 = (pl_lk1.get("data") or {}).get("likeCount") if isinstance(pl_lk1, dict) else None
            like2 = (pl_lk2.get("data") or {}).get("likeCount") if isinstance(pl_lk2, dict) else None
            liked1 = (pl_lk1.get("data") or {}).get("liked") if isinstance(pl_lk1, dict) else None
            liked_un = (pl_ulk.get("data") or {}).get("liked") if isinstance(pl_ulk, dict) else None
            self.check(
                "评论点赞幂等与取消",
                st_cm == 200
                and bool(temp_comment_id)
                and st_lk1 == 200
                and st_lk2 == 200
                and st_ulk == 200
                and st_lk3 == 200
                and like1 == like2
                and liked1 is True
                and liked_un is False
                and (pl_lk3.get("data") or {}).get("liked") is True,
                f"POST x2/DELETE/POST /comments/{temp_comment_id}/likes",
                "首次+1、重复不累加、取消 liked=false、再次点赞 liked=true",
                f"like1={like1}, like2={like2}, liked1={liked1}, un={liked_un}",
            )

            st_self_report, _, pl_self_report = self.request_json(
                "POST",
                f"/api/v1/comments/{temp_comment_id}/reports",
                body={"reason": "自己举报自己应被拒绝"},
                token=self.smoke_token,
            )
            st_report, _, pl_report = self.request_json(
                "POST",
                f"/api/v1/comments/{temp_comment_id}/reports",
                body={"reason": "冒烟举报测试原因"},
                token=self.haiyan_token,
            )
            st_reported, _, pl_reported = self.request_json(
                "GET",
                f"/api/v1/admin/comments?postId={target_post}&reportedOnly=true&page=1&pageSize=50",
                token=self.admin_token,
            )
            reported_items = (
                ((pl_reported.get("data") or {}).get("items") or [])
                if isinstance(pl_reported, dict)
                else []
            )
            reported_row = next(
                (it for it in reported_items if it.get("commentId") == temp_comment_id), None
            )
            st_hot_cm, _, pl_hot_cm = self.request_json(
                "GET",
                f"/api/v1/public/posts/{target_post}/comments?sort=HOT&page=1&pageSize=20",
                token=self.yufeng_token,
            )
            hot_comments = (
                ((pl_hot_cm.get("data") or {}).get("items") or [])
                if isinstance(pl_hot_cm, dict)
                else []
            )
            hot_row = next(
                (it for it in hot_comments if it.get("commentId") == temp_comment_id), None
            )
            hot_counts = [int(it.get("likeCount") or 0) for it in hot_comments]
            self.check(
                "评论举报、自身举报拦截与后台 reportedOnly",
                st_self_report == 400
                and isinstance(pl_self_report, dict)
                and pl_self_report.get("code") == CODE_CANNOT_REPORT_OWN_COMMENT
                and st_report == 200
                and st_reported == 200
                and reported_row is not None
                and int(reported_row.get("reportCount") or 0) >= 1
                and reported_row.get("latestReportReason") == "冒烟举报测试原因"
                and st_hot_cm == 200
                and hot_row is not None
                and int(hot_row.get("likeCount") or 0) >= 1
                and hot_counts == sorted(hot_counts, reverse=True),
                f"report self/other + GET /admin/comments?reportedOnly=true + comments?sort=HOT ({temp_comment_id})",
                "自身=400/40004；举报=200；后台筛选命中；HOT 中 likeCount>=1 且降序",
                f"self={st_self_report}/{pl_self_report.get('code') if isinstance(pl_self_report, dict) else ''}, report={st_report}, admin={st_reported}, reported={reported_row is not None}, hot={st_hot_cm}, counts={hot_counts}",
            )
        finally:
            for cid in reversed(created_comment_ids):
                self.request_json("DELETE", f"/api/v1/comments/{cid}", token=self.smoke_token)
            if rated_incomplete:
                self.request_json(
                    "PUT",
                    f"/api/v1/posts/{target_post}/rating",
                    body={"score": 5},
                    token=self.smoke_token,
                )

    # ---------- 7. 管理后台看板、RBAC、内容下架恢复及账号安全闭环 ----------
    def verify_admin_and_account_lifecycle(self) -> None:
        # 7.1 统计看板全量字段与近 7 日趋势
        st_stat, _, pl_stat = self.request_json("GET", "/api/v1/admin/stats/overview", token=self.admin_token)
        stat_data = (pl_stat.get("data") or {}) if isinstance(pl_stat, dict) else {}
        required_keys = {
            "totalUsers",
            "todayNewUsers",
            "todayDau",
            "asOfDate",
            "dailyTrends",
            "totalPosts",
            "topTags",
            "contentTypeDistribution",
            "topRatedPosts",
        }
        trends = stat_data.get("dailyTrends") or []
        self.check(
            "后台统计看板概览与 7 日趋势",
            st_stat == 200
            and required_keys.issubset(stat_data.keys())
            and len(trends) == 7
            and all("postCount" in item for item in trends)
            and len(stat_data.get("activeUsers") or []) >= 1
            and int(stat_data.get("totalUsers") or 0) >= 6
            and int(stat_data.get("totalPosts") or 0) >= 18
            and len(stat_data.get("topRatedPosts") or []) >= 3
            and len(stat_data.get("topTags") or []) >= 5,
            "GET /api/v1/admin/stats/overview",
            "200 + 字段齐全 + 7 日 postCount + activeUsers + 高分榜/热门标签非空",
            f"{st_stat} + users={stat_data.get('totalUsers')} + posts={stat_data.get('totalPosts')} + active={len(stat_data.get('activeUsers') or [])}",
        )

        # 默认仅验证本地输入校验：51 字已有标签在配额与上游之前被拒；不读宿主机 LLM_API_KEY、不访问外网
        long_tag = "标" * 51
        st_ai, _, pl_ai = self.request_json(
            "POST",
            "/api/v1/ai/publish-assist",
            body={
                "title": "冒烟 AI 输入护栏测试",
                "content": "验证 existingTags 超长时在配额与上游之前被拦截。",
                "existingTags": [long_tag],
            },
            token=self.yufeng_token,
        )
        self.check(
            "AI 已有标签超过 50 字输入校验拦截（10400）",
            st_ai == 400 and isinstance(pl_ai, dict) and pl_ai.get("code") == CODE_BAD_REQUEST,
            "POST /api/v1/ai/publish-assist (existingTags 含 51 字标签)",
            "400 + code 10400",
            f"{st_ai} + {pl_ai.get('code') if isinstance(pl_ai, dict) else pl_ai}",
        )

        # 7.2 RBAC 角色保护与权限树、敏感词检测
        st_roles, _, pl_roles = self.request_json("GET", "/api/v1/admin/roles", token=self.admin_token)
        roles = (pl_roles.get("data") or []) if isinstance(pl_roles, dict) else []
        role_user = next((r for r in roles if r.get("code") == "ROLE_USER"), None)
        st_del_role, _, pl_del_role = self.request_json(
            "DELETE", f"/api/v1/admin/roles/{(role_user or {}).get('roleId')}", token=self.admin_token
        )
        st_tree, _, pl_tree = self.request_json("GET", "/api/v1/admin/permissions/tree", token=self.admin_token)
        self.check(
            "后台 RBAC 内置角色禁删（70001）与权限树查询",
            st_roles == 200
            and st_del_role == 400
            and isinstance(pl_del_role, dict)
            and pl_del_role.get("code") == CODE_BUILTIN_ROLE_DELETE
            and st_tree == 200
            and isinstance((pl_tree.get("data") if isinstance(pl_tree, dict) else None), list),
            "GET /roles + DELETE ROLE_USER + GET /permissions/tree",
            "内置角色删除返 400/70001 且权限树 200",
            f"del_role={st_del_role}/{pl_del_role.get('code') if isinstance(pl_del_role, dict) else ''}, tree={st_tree}",
        )

        st_sw, _, pl_sw = self.request_json(
            "POST",
            "/api/v1/admin/sensitive-words/check",
            body={"text": f"包含{HIGH_SENSITIVE_WORD}的文本"},
            token=self.admin_token,
        )
        sw_data = (pl_sw.get("data") or {}) if isinstance(pl_sw, dict) else {}
        self.check(
            "后台敏感词在线检测",
            st_sw == 200 and sw_data.get("hit") is True and sw_data.get("highestLevel") == "HIGH",
            "POST /api/v1/admin/sensitive-words/check",
            "200 + hit=true + highestLevel=HIGH",
            f"{st_sw} + {sw_data}",
        )

        # 7.3 作品后台下架与恢复（使用临时作品并在 finally 中软删）
        gov_post_id = ""
        try:
            _, _, pl_gp = self.request_json(
                "POST",
                "/api/v1/posts",
                body={"title": "冒烟治理下架测试", "content": "验证后台下架与恢复。", "visibility": "PUBLIC"},
                token=self.smoke_token,
            )
            gov_post_id = ((pl_gp.get("data") or {}).get("postId") or "") if isinstance(pl_gp, dict) else ""
            st_td, _, _ = self.request_json(
                "POST", f"/api/v1/admin/posts/{gov_post_id}/takedown", token=self.admin_token
            )
            st_guest_td, _, _ = self.request_json("GET", f"/api/v1/public/posts/{gov_post_id}")
            st_author_td, _, _ = self.request_json(
                "GET", f"/api/v1/public/posts/{gov_post_id}", token=self.smoke_token
            )
            st_rs, _, _ = self.request_json(
                "POST", f"/api/v1/admin/posts/{gov_post_id}/restore", token=self.admin_token
            )
            st_guest_rs, _, _ = self.request_json("GET", f"/api/v1/public/posts/{gov_post_id}")
            self.check(
                "后台作品下架与恢复可见性流转",
                st_td == 200 and st_guest_td == 404 and st_author_td == 200 and st_rs == 200 and st_guest_rs == 200,
                f"takedown -> guest(404)/author(200) -> restore -> guest(200) ({gov_post_id})",
                "200 / 404 / 200 / 200 / 200",
                f"{st_td}/{st_guest_td}/{st_author_td}/{st_rs}/{st_guest_rs}",
            )
        finally:
            if gov_post_id:
                self.request_json("DELETE", f"/api/v1/posts/{gov_post_id}", token=self.smoke_token)

        # 7.4 个人资料编辑还原、后台封禁/解封、改密/还原与登出即刻失效（全部带 finally 兜底）
        try:
            st_pf, _, _ = self.request_json(
                "PUT",
                "/api/v1/auth/profile",
                body={"nickname": "冒烟测试临时名", "bio": "临时简介"},
                token=self.smoke_token,
            )
            _, _, pl_me_pf = self.request_json("GET", "/api/v1/auth/me", token=self.smoke_token)
            nick = ((pl_me_pf.get("data") or {}).get("nickname")) if isinstance(pl_me_pf, dict) else ""
            self.check(
                "个人资料编辑即时生效",
                st_pf == 200 and nick == "冒烟测试临时名",
                "PUT /api/v1/auth/profile -> GET /api/v1/auth/me",
                "200 + nickname=冒烟测试临时名",
                f"{st_pf} + nickname={nick}",
            )
        finally:
            self.request_json(
                "PUT",
                "/api/v1/auth/profile",
                body={"nickname": "冒烟测试", "bio": "仅供自动化冒烟使用，请勿用于课堂演示。"},
                token=self.smoke_token,
            )

        try:
            st_ban, _, _ = self.request_json(
                "PUT",
                f"/api/v1/admin/users/{self.smoke_id}/status",
                body={"status": "BANNED"},
                token=self.admin_token,
            )
            st_ban_login, pl_ban_login, _, _ = self.login_as(SMOKE_USERNAME, DEFAULT_PASSWORD)
            self.check(
                "后台封禁账号后禁止登录（20004）",
                st_ban == 200 and st_ban_login == 403 and pl_ban_login.get("code") == CODE_ACCOUNT_BANNED,
                f"PUT /api/v1/admin/users/{self.smoke_id}/status BANNED",
                "封禁 200 且登录返 403/20004",
                f"ban={st_ban}, login={st_ban_login}/{pl_ban_login.get('code')}",
            )
        finally:
            self.request_json(
                "PUT",
                f"/api/v1/admin/users/{self.smoke_id}/status",
                body={"status": "NORMAL"},
                token=self.admin_token,
            )
            _, _, self.smoke_token, _ = self.login_as(SMOKE_USERNAME, DEFAULT_PASSWORD)

        temp_password = DEFAULT_PASSWORD + "Temp"
        switched_to_temp = False
        temp_token = ""
        try:
            st_pw, _, _ = self.request_json(
                "PUT",
                "/api/v1/auth/password",
                body={"oldPassword": DEFAULT_PASSWORD, "newPassword": temp_password},
                token=self.smoke_token,
            )
            switched_to_temp = st_pw == 200
            st_old, pl_old, _, _ = self.login_as(SMOKE_USERNAME, DEFAULT_PASSWORD)
            st_new, _, temp_token, _ = self.login_as(SMOKE_USERNAME, temp_password)
            self.check(
                "修改密码后旧密码失效且新密码可登录",
                st_pw == 200
                and st_old == 400
                and pl_old.get("code") == CODE_INVALID_CREDENTIALS
                and st_new == 200
                and bool(temp_token),
                "PUT /api/v1/auth/password",
                "改密 200 + 旧密码 400/20103 + 新密码 200",
                f"pw={st_pw}, old={st_old}, new={st_new}",
            )
        finally:
            if switched_to_temp:
                if not temp_token:
                    _, _, temp_token, _ = self.login_as(SMOKE_USERNAME, temp_password)
                if temp_token:
                    self.request_json(
                        "PUT",
                        "/api/v1/auth/password",
                        body={"oldPassword": temp_password, "newPassword": DEFAULT_PASSWORD},
                        token=temp_token,
                    )
            _, _, self.smoke_token, _ = self.login_as(SMOKE_USERNAME, DEFAULT_PASSWORD)

        st_out, _, _ = self.request_json("POST", "/api/v1/auth/logout", token=self.smoke_token)
        st_expired, _, pl_expired = self.request_json("GET", "/api/v1/auth/me", token=self.smoke_token)
        self.check(
            "退出登录后旧令牌立即失效",
            st_out == 200
            and st_expired == 401
            and isinstance(pl_expired, dict)
            and pl_expired.get("code") in (CODE_UNAUTHORIZED, CODE_SESSION_EXPIRED),
            "POST /api/v1/auth/logout -> GET /api/v1/auth/me",
            "logout=200 且旧令牌返 401 + 20001/20006",
            f"logout={st_out}, me={st_expired}/{pl_expired.get('code') if isinstance(pl_expired, dict) else pl_expired}",
        )

    def verify_live_llm(self) -> None:
        st_ai, _, pl_ai = self.request_json(
            "POST",
            "/api/v1/ai/publish-assist",
            body={"title": "冒烟 AI 真实模型检查", "content": "记录周末海边散步与手冲咖啡。"},
            token=self.yufeng_token,
            timeout=max(self.timeout, 15.0),
        )
        data = (pl_ai.get("data") or {}) if isinstance(pl_ai, dict) else {}
        suggested_tags = data.get("suggestedTags")
        polished = data.get("polishedContent")
        summary = data.get("summary")
        self.check(
            "AI 真实模型调用（--with-llm）",
            st_ai == 200
            and isinstance(pl_ai, dict)
            and pl_ai.get("code") == CODE_OK
            and isinstance(suggested_tags, list)
            and all(isinstance(tag, str) and tag for tag in suggested_tags)
            and isinstance(polished, str)
            and bool(polished.strip())
            and isinstance(summary, str)
            and bool(summary.strip()),
            "POST /api/v1/ai/publish-assist (--with-llm)",
            "200 + code 0 + suggestedTags 列表 + polishedContent/summary 非空",
            f"{st_ai} + {pl_ai.get('code') if isinstance(pl_ai, dict) else pl_ai} + keys={sorted(data) if isinstance(data, dict) else data}",
        )

    def run(self) -> int:
        print(f"Landfall 全栈端到端冒烟测试 -> API: {self.base_url}")
        if not self.skip_web:
            print(f"前端容器 -> web-user: {self.web_user_url} | web-admin: {self.web_admin_url}")
        print("-" * 78)
        try:
            self.verify_web_containers()
            if self.verify_health_and_auth():
                self.verify_profile_and_follow()
                self.verify_feed_search_and_visibility()
                self.verify_object_storage_media()
                self.verify_interactions_and_avalon()
                self.verify_admin_and_account_lifecycle()
                if self.with_llm:
                    self.verify_live_llm()
        except ConnectionError as err:
            self.check("网络连接稳定性", False, str(err), "服务可达", "连接失败")
        return self._print_summary()

    def _print_summary(self) -> int:
        print("-" * 78)
        for res in self.results:
            line = f"[{res.status}] {res.name}"
            if res.status == FAIL and res.expected:
                line += f" | 期望: {res.expected} | 实际: {res.actual}"
            print(line)
            if res.status == FAIL and res.detail:
                print(f"       {res.detail}")
        passed = sum(1 for r in self.results if r.status == PASS)
        failed = sum(1 for r in self.results if r.status == FAIL)
        print("-" * 78)
        print(f"汇总：PASS={passed} FAIL={failed} 共 {len(self.results)} 项")
        return 1 if failed > 0 or len(self.results) == 0 else 0


def write_markdown(runner: SmokeRunner, path: str, exit_code: int) -> None:
    passed = sum(1 for r in runner.results if r.status == PASS)
    failed = sum(1 for r in runner.results if r.status == FAIL)
    lines = [
        "# Landfall 端到端冒烟报告",
        "",
        f"- 后端地址：{runner.base_url}",
        f"- 生成时间：{time.strftime('%Y-%m-%dT%H:%M:%S%z')}",
        f"- 汇总：PASS={passed} FAIL={failed} 共 {len(runner.results)} 项",
        f"- 退出码：{exit_code}",
        "",
        "| # | 结果 | 用例 | 说明 |",
        "| :--- | :--- | :--- | :--- |",
    ]
    for idx, res in enumerate(runner.results, start=1):
        detail = (res.detail or "").replace("|", "\\|")
        if res.status == FAIL and res.expected:
            detail = f"期望 {res.expected}；实际 {res.actual}；{detail}"
        lines.append(f"| {idx} | {res.status} | {res.name} | {detail} |")
    Path(path).write_text("\n".join(lines) + "\n", encoding="utf-8")
    print(f"Markdown 报告已写入 {path}")


def main(argv: list[str] | None = None) -> int:
    dotenv = load_dotenv(REPO_ROOT / ".env")
    api_port = os.environ.get("SERVER_PORT") or dotenv.get("SERVER_PORT") or "8080"
    user_port = os.environ.get("WEB_USER_PORT") or dotenv.get("WEB_USER_PORT") or "5173"
    admin_port = os.environ.get("WEB_ADMIN_PORT") or dotenv.get("WEB_ADMIN_PORT") or "5174"
    admin_user = os.environ.get("BOOTSTRAP_ADMIN_USERNAME") or dotenv.get("BOOTSTRAP_ADMIN_USERNAME") or DEFAULT_ADMIN_USERNAME
    admin_pass = os.environ.get("BOOTSTRAP_ADMIN_PASSWORD") or dotenv.get("BOOTSTRAP_ADMIN_PASSWORD") or DEFAULT_ADMIN_PASSWORD

    parser = argparse.ArgumentParser(description="Landfall 全栈端到端冒烟脚本")
    parser.add_argument("--base-url", default=f"http://127.0.0.1:{api_port}", help="后端服务地址")
    parser.add_argument("--web-user-url", default=f"http://127.0.0.1:{user_port}", help="用户端容器地址")
    parser.add_argument("--web-admin-url", default=f"http://127.0.0.1:{admin_port}", help="管理后台容器地址")
    parser.add_argument("--skip-web", action="store_true", help="跳过双前端容器探测（仅验证后端与对象存储）")
    parser.add_argument("--require-hls", action="store_true", help="要求短视频已完成 HLS 转码（需 media-worker 在运行）")
    parser.add_argument("--with-llm", action="store_true", help="显式发起真实 LLM 调用检查（默认不启用，不进入 make verify）")
    parser.add_argument("--username", default=DEFAULT_USERNAME, help="演示主账号")
    parser.add_argument("--password", default=DEFAULT_PASSWORD, help="演示主账号密码")
    parser.add_argument("--admin-username", default=admin_user, help="管理员账号")
    parser.add_argument("--admin-password", default=admin_pass, help="管理员密码")
    parser.add_argument("--timeout", type=float, default=8.0, help="单次请求超时秒数")
    parser.add_argument("--json", dest="json_path", default="", help="输出 JSON 报告路径")
    parser.add_argument("--markdown", dest="markdown_path", default="", help="输出 Markdown 报告路径")
    args = parser.parse_args(argv)

    runner = SmokeRunner(
        base_url=args.base_url,
        web_user_url=args.web_user_url,
        web_admin_url=args.web_admin_url,
        skip_web=args.skip_web,
        require_hls=args.require_hls,
        with_llm=args.with_llm,
        username=args.username,
        password=args.password,
        admin_username=args.admin_username,
        admin_password=args.admin_password,
        timeout=args.timeout,
    )
    exit_code = runner.run()

    if args.json_path:
        report = {
            "baseUrl": args.base_url,
            "webUserUrl": None if args.skip_web else args.web_user_url,
            "webAdminUrl": None if args.skip_web else args.web_admin_url,
            "generatedAt": time.strftime("%Y-%m-%dT%H:%M:%S%z"),
            "exitCode": exit_code,
            "results": [asdict(r) for r in runner.results],
        }
        Path(args.json_path).write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        print(f"JSON 报告已写入 {args.json_path}")

    if args.markdown_path:
        write_markdown(runner, args.markdown_path, exit_code)

    return exit_code


if __name__ == "__main__":
    sys.exit(main())
